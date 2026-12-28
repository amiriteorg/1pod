package app.onepod.core

import java.io.File
import java.net.URI
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/NavigationPlaybackTests.swift.

class NavigationPlaybackTests {
    @Test fun testLibraryImportAlbumNowPlaying() {
        val demo = DemoCatalog.tracks(audioDirectory = Fixture.audio)
        var state = NavigationState.launch(demo = demo, owned = emptyList(), savedCollection = null, checkpoint = null, settings = PlayerSettings())
        assertEquals(Page.NowPlaying(seekMode = false), state.page)
        assertEquals("orbit", state.selectedTrackID?.rawValue)
        state = reduce(state, NavCommand.ShowLibrary, demo).state
        assertEquals(Surface.library, state.surface)
        state = reduce(state, NavCommand.OpenImport, demo).state
        assertEquals(Page.ImportMusic(index = 0), state.page)
        val present = reduce(state, NavCommand.Select, demo)
        assertEquals(ImportPresentation.files, present.effect.present)
        assertEquals(HapticCue.centerPress, present.effect.feedback.haptic)

        val owned = sampleTrack(id = "owned-1", title = "glass", album = "Rips", folder = "Rips")
        state = reduce(present.state, NavCommand.ImportFinished(added = 1, loaded = null), listOf(owned)).state
        assertEquals(CollectionKind.owned, state.collection)
        assertEquals(Page.Songs(index = 0), state.page)
        state = reduce(state, NavCommand.ShowLibrary, listOf(owned)).state
        state = reduce(state, NavCommand.OpenAlbum(AlbumKey(artist = "Artist", title = "Rips")), listOf(owned)).state
        val album = state.page as? Page.Album ?: fail("expected the album")
        assertEquals("Rips", album.key.title)
        assertEquals(0, album.index)
        val playing = reduce(state, NavCommand.Select, listOf(owned))
        assertEquals(Page.NowPlaying(seekMode = false), playing.state.page)
        assertEquals(TransportRequest.Play(owned.id), playing.effect.transport)
        assertEquals(Surface.player, playing.state.surface)
    }

    @Test fun testAnImportLeavesNowPlayingOnWhatIsLoaded() {
        val older = sampleTrack(id = "older", title = "Aardvark")
        val playing = sampleTrack(id = "playing", title = "Shout")
        val tracks = listOf(older, playing)
        val state = NavigationState(surface = Surface.player, page = Page.NowPlaying(seekMode = false), collection = CollectionKind.owned, selectedTrackID = playing.id)
        // A song plays while an import finishes: the display stays on it, so Play goes on with it.
        val kept = reduce(state, NavCommand.ImportFinished(added = 1, loaded = playing.id), tracks).state
        assertEquals(Page.Songs(index = 0), kept.page)
        assertEquals(playing.id, kept.selectedTrackID)
        // A demo song stays named too, though the collection is now the owned one.
        val demo = NavigationState(surface = Surface.player, page = Page.Home(index = 0), collection = CollectionKind.demo, selectedTrackID = id("orbit"))
        val fromDemo = reduce(demo, NavCommand.ImportFinished(added = 2, loaded = id("orbit")), tracks).state
        assertEquals(CollectionKind.owned, fromDemo.collection)
        assertEquals("orbit", fromDemo.selectedTrackID?.rawValue)
        // With nothing loaded, the first song is the one Play starts.
        val idle = NavigationState(surface = Surface.player, page = Page.Home(index = 0), collection = CollectionKind.demo, selectedTrackID = id("orbit"))
        assertEquals(older.id, reduce(idle, NavCommand.ImportFinished(added = 2, loaded = null), tracks).state.selectedTrackID)
    }

    @Test fun testWheelBoundaryDoesNotTickAndDisabledHapticsStayQuiet() {
        val track = sampleTrack(id = "a")
        var state = NavigationState(
            surface = Surface.player,
            page = Page.Home(index = 0),
            collection = CollectionKind.demo,
            selectedTrackID = track.id,
            settings = PlayerSettings(haptics = false, clicks = false),
        )
        val stuck = reduce(state, NavCommand.Wheel(-1), listOf(track))
        assertEquals(Page.Home(index = 0), stuck.state.page)
        assertNull(stuck.effect.feedback.haptic)
        assertFalse(stuck.effect.feedback.click)
        state = state.copy(settings = state.settings.copy(haptics = true))
        val moved = reduce(state, NavCommand.Wheel(1), listOf(track))
        assertEquals(Page.Home(index = 1), moved.state.page)
        assertEquals(HapticCue.selection, moved.effect.feedback.haptic)
        val seek = reduce(
            NavigationState(surface = Surface.player, page = Page.NowPlaying(seekMode = false), collection = CollectionKind.demo, selectedTrackID = track.id),
            NavCommand.Wheel(2),
            listOf(track),
        )
        assertEquals(Page.NowPlaying(seekMode = true), seek.state.page)
        assertEquals(TransportRequest.Seek(by = 4.0), seek.effect.transport)
    }

    /** Every page that says the collection is empty leads on to Import with the center, as its words do when touched. */
    @Test fun testTheCenterOnAnEmptyCollectionOpensImport() {
        fun press(page: Page, command: NavCommand = NavCommand.Select, playing: TrackID? = null): NavigationState =
            reduce(NavigationState(surface = Surface.player, page = page, collection = CollectionKind.owned, selectedTrackID = playing), command, emptyList()).state
        for (page in listOf(Page.Songs(index = 0), Page.Artists(index = 0), Page.Albums(index = 0), Page.Folders(index = 0), Page.Genres(index = 0), Page.Shelf(index = 0), Page.NowPlaying(seekMode = false))) {
            assertEquals(Page.ImportMusic(index = 0), press(page).page, "$page")
            assertEquals(listOf<Page>(page), press(page).backStack)
            assertEquals(page, press(page, NavCommand.Wheel(3)).page, "nothing to turn through")
        }
        val music = menuRows(Page.Music(index = 0), emptyList(), CollectionKind.owned, PlayerSettings())
        val shuffle = music.indexOfFirst { it.action == MenuAction.ShuffleSongs }.takeIf { it >= 0 } ?: fail("no Shuffle Songs row")
        assertEquals(Page.ImportMusic(index = 0), press(Page.Music(index = shuffle)).page)
        // A station playing with no songs on the phone still has a Now Playing of its own.
        assertEquals(Page.NowPlaying(seekMode = true), press(Page.NowPlaying(seekMode = false), playing = id("radio-1")).page)
    }

    @Test fun testLibraryToggleKeepsTheLibrarySurface() {
        val demo = listOf(sampleTrack(id = "demo", title = "Low Orbit"))
        val state = NavigationState(surface = Surface.library, page = Page.Home(index = 0), collection = CollectionKind.demo, selectedTrackID = demo[0].id)
        val step = reduce(state, NavCommand.ToggleCollection, demo)
        assertEquals(CollectionKind.owned, step.state.collection)
        assertEquals(Surface.library, step.state.surface)
        assertNull(step.state.selectedTrackID)
    }

    @Test fun testMenuOrderReachesImport() {
        val track = sampleTrack(id = "a")
        var state = NavigationState(surface = Surface.player, page = Page.Home(index = 5), collection = CollectionKind.demo, selectedTrackID = track.id)
        state = reduce(state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.ImportMusic(index = 0), state.page)
        val folder = reduce(state, NavCommand.Wheel(1), listOf(track))
        assertEquals(Page.ImportMusic(index = 1), folder.state.page)
        assertEquals(ImportPresentation.folder, reduce(folder.state, NavCommand.Select, listOf(track)).effect.present)
        val link = reduce(folder.state, NavCommand.Wheel(1), listOf(track))
        assertEquals(Page.ImportMusic(index = 2), link.state.page)
        assertEquals(ImportPresentation.link, reduce(link.state, NavCommand.Select, listOf(track)).effect.present)
        val books = reduce(reduce(link.state, NavCommand.Wheel(1), listOf(track)).state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.Archive(ArchiveShelf.books, index = 0), books.page)
        assertEquals(Page.ImportMusic(index = 3), reduce(books, NavCommand.Menu, listOf(track)).state.page)
        val music = reduce(reduce(link.state, NavCommand.Wheel(2), listOf(track)).state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.Archive(ArchiveShelf.music, index = 0), music.page)
    }

    @Test fun testExtrasOpenFromHomeAndMenuBacksOutOfAnApp() {
        val track = sampleTrack(id = "a")
        val home = menuRows(Page.Home(index = 0), listOf(track), CollectionKind.demo, PlayerSettings())
        val extrasRow = home.indexOfFirst { it.action == MenuAction.OpenExtras }.takeIf { it >= 0 } ?: fail("no Extras row")
        assertEquals(MenuAction.OpenImport, home[5].action)
        assertEquals(MenuAction.OpenSettings, home.lastOrNull()?.action)

        var state = NavigationState(surface = Surface.player, page = Page.Home(index = extrasRow), collection = CollectionKind.demo, selectedTrackID = track.id)
        state = reduce(state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.Extras(index = 0), state.page)
        val rows = menuRows(state.page, listOf(track), CollectionKind.demo, PlayerSettings())
        assertEquals(listOf("Camera", "Photos", "Clock", "Snake", "Brick", "Music Quiz"), rows.map { it.title })

        state = reduce(state, NavCommand.Wheel(3), listOf(track)).state
        state = reduce(state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.Extra(ExtraApp.snake), state.page)
        assertEquals("Snake", state.page.title)

        // An app owns the wheel. The reducer leaves the page alone and asks for no transport.
        val turned = reduce(state, NavCommand.Wheel(2), listOf(track))
        assertEquals(Page.Extra(ExtraApp.snake), turned.state.page)
        assertNull(turned.effect.transport)
        assertNull(reduce(state, NavCommand.Next, listOf(track)).effect.transport)

        state = reduce(state, NavCommand.Menu, listOf(track)).state
        assertEquals(Page.Extras(index = 3), state.page)
        state = reduce(state, NavCommand.Menu, listOf(track)).state
        assertEquals(Page.Home(index = extrasRow), state.page)
    }

    @Test fun testPodcastsOpenFromHomeAndTheReducerLeavesTheirRowsToTheApp() {
        val track = sampleTrack(id = "a")
        val home = menuRows(Page.Home(index = 0), listOf(track), CollectionKind.demo, PlayerSettings())
        val row = home.indexOfFirst { it.action == MenuAction.OpenPodcasts }.takeIf { it >= 0 } ?: fail("no Podcasts row")
        assertEquals(listOf("Now Playing", "Music", "Audiobooks", "Podcasts", "Radio", "Import", "Extras", "Settings"), home.map { it.title })

        val music = menuRows(Page.Music(index = 0), listOf(track), CollectionKind.demo, PlayerSettings())
        assertEquals(listOf("Album Shelf", "Playlists", "Artists", "Albums", "Songs", "Folders", "Search", "Shuffle Songs"), music.map { it.title })

        var state = NavigationState(surface = Surface.player, page = Page.Home(index = row), collection = CollectionKind.demo, selectedTrackID = track.id)
        state = reduce(state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.Podcasts(index = 0), state.page)
        assertTrue(menuRows(state.page, listOf(track), CollectionKind.demo, PlayerSettings()).isEmpty())
        assertEquals(Page.Podcasts(index = 0), reduce(state, NavCommand.Wheel(1), listOf(track)).state.page)

        val show = PodcastRef(feed = "https://example.org/feed.xml", title = "Night Signals")
        state = state.copy(backStack = state.backStack + state.page)
        state = state.copy(page = Page.PodcastShow(show, index = 4))
        assertEquals("Night Signals", state.page.title)
        assertEquals(4, state.page.index)
        assertEquals(Page.PodcastShow(show, index = 2), state.page.replacingIndex(2))
        state = reduce(state, NavCommand.Menu, listOf(track)).state
        assertEquals(Page.Podcasts(index = 0), state.page)
        state = reduce(state, NavCommand.Menu, listOf(track)).state
        assertEquals(Page.Home(index = row), state.page)
    }

    @Test fun testPodcastFeedAndDirectoryParsing() {
        val feed = """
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
        """.trimIndent()
        val parsed = parsePodcastFeed(feed.toByteArray(Charsets.UTF_8))
        assertEquals("Night Signals", parsed.title)
        assertEquals("Relay Desk", parsed.author)
        assertEquals("https://example.org/a.png", parsed.artwork, "falls back to the RSS image when there is no iTunes image")
        val withCover = feed.replace("<itunes:author>", "<itunes:image href=\"https://example.org/cover.jpg\"/><itunes:author>")
        assertEquals("https://example.org/cover.jpg", parsePodcastFeed(withCover.toByteArray(Charsets.UTF_8)).artwork)
        assertEquals(listOf("Newer & louder", "Older one"), parsed.episodes.map { it.title })
        assertEquals("https://cdn.example.org/ep2.m4a", parsed.episodes[0].id)
        assertEquals(754.0, parsed.episodes[0].duration)
        assertNull(parsed.episodes[0].byteLength)
        assertEquals("ep-1", parsed.episodes[1].id)
        assertEquals(3723.0, parsed.episodes[1].duration)
        assertEquals(1234L, parsed.episodes[1].byteLength)
        assertEquals(1, parsePodcastFeed(feed.toByteArray(Charsets.UTF_8), limit = 1).episodes.size)
        assertTrue(parsePodcastFeed("not xml".toByteArray(Charsets.UTF_8)).episodes.isEmpty())

        assertEquals("https://cdn.example.org/ep1.mp3?x=1", secureURL(parsed.episodes[1].audio))
        assertEquals("Newer louder part 2 3.m4a", episodeFileName(title = "Newer & louder: part 2/3", audio = parsed.episodes[0].audio))
        assertEquals("Episode.mp3", episodeFileName(title = "///", audio = "https://x.example/stream"))
        assertNull(podcastDuration("soon"))

        val directory = """
            {"resultCount":3,"results":[
              {"collectionName":"Night Signals","artistName":"Relay Desk","feedUrl":"https://example.org/feed.xml","artworkUrl100":"https://example.org/100.jpg","artworkUrl600":"https://example.org/600.jpg"},
              {"collectionName":"No feed here","artistName":"Nobody"},
              {"collectionName":"Night Signals again","artistName":"Relay Desk","feedUrl":"https://example.org/feed.xml"}
            ]}
        """.trimIndent()
        val shows = parsePodcastSearch(directory.toByteArray(Charsets.UTF_8))
        assertEquals(listOf(PodcastShow(feed = "https://example.org/feed.xml", title = "Night Signals", author = "Relay Desk", artwork = "https://example.org/600.jpg")), shows)
        assertFails { parsePodcastSearch("{}".toByteArray(Charsets.UTF_8)) }

        val query = assertNotNull(podcastSearchURL(term = "  wave form & co "))
        assertEquals("itunes.apple.com", WebAddress.url(query)?.urlHost)
        assertTrue(query.contains("term=wave%20form%20%26%20co"))
        assertNull(podcastSearchURL(term = "   "))
    }

    @Test fun testSongIndexRanksTitleFirstAndForgivesOneWrongLetter() {
        fun track(id: String, title: String, artist: String, album: String, available: Boolean = true): Track =
            Track(
                id = id(id), collection = CollectionKind.owned, relativePath = "Rips/$album/$title.flac", byteLength = 1,
                modifiedAtMillis = 0, title = title, artist = artist, album = album, albumArtist = "", disc = 1, trackNumber = 1,
                format = AudioFormat.flac, folder = "Rips", available = available,
            )
        val index = SongIndex(
            listOf(
                track("a", "Harbour Lights", "Señor Ámbar", "Low Tide"),
                track("b", "Night Harbour", "Relay Desk", "Signals"),
                track("c", "Signal Fire", "The Harbour Band", "Embers"),
                track("d", "Tide Tables", "Relay Desk", "Harbour Lights Live"),
                track("e", "Gone", "Nobody", "Missing", available = false),
            ),
        )
        assertEquals(4, index.count)
        assertEquals(listOf("a", "b", "c", "d"), index.search("harbour").map { it.id.rawValue })
        assertEquals(listOf("a", "d"), index.search("harb li").map { it.id.rawValue })
        assertEquals(listOf("a"), index.search("SENOR ambar").map { it.id.rawValue })
        assertEquals(listOf("b"), index.search("relay signals").map { it.id.rawValue })
        assertEquals(listOf("a", "b", "c", "d"), index.search("harbor").map { it.id.rawValue }, "one letter off still finds harbour")
        assertEquals(4, index.search("rips").size)
        assertTrue(index.search("gone").isEmpty())
        assertTrue(index.search("   ").isEmpty())
        assertTrue(index.search("zebra").isEmpty())
        assertEquals(2, index.search("harbour", limit = 2).size)
        assertTrue(SongIndex.oneEditApart("tide", "tied") == false)
        assertTrue(SongIndex.oneEditApart("tide", "tides"))
        assertTrue(SongIndex.oneEditApart("tide", "tile"))
    }

    @Test fun testSmartPlaylistsFollowHistoryAndTheMixHoldsForADay() {
        fun track(id: String, artist: String, format: AudioFormat = AudioFormat.mp3, available: Boolean = true): Track =
            Track(
                id = id(id), collection = CollectionKind.owned, relativePath = "$id.${format.rawValue}", byteLength = 1,
                modifiedAtMillis = 0, title = id, artist = artist, album = "", albumArtist = "", disc = 1, trackNumber = 1,
                format = format, folder = "", available = available,
            )
        val tracks = listOf(
            track("one", artist = "A"), track("two", artist = "A", format = AudioFormat.flac), track("three", artist = "B"),
            track("four", artist = "B", format = AudioFormat.wav), track("five", artist = "C"), track("lost", artist = "C", available = false),
        )
        var history: PlayHistory = emptyMap()
        history = recordPlay(history, track = tracks[2].id, atMillis = 1_000)
        history = recordPlay(history, track = tracks[0].id, atMillis = 2_000)
        history = recordPlay(history, track = tracks[0].id, atMillis = 3_000)
        history = recordPlay(history, track = tracks[5].id, atMillis = 9_000)
        fun ids(kind: SmartPlaylist, day: Long = 20_000, limit: Int = 50): List<String> =
            smartPlaylist(kind, tracks = tracks, history = history, day = day, limit = limit).map { it.id.rawValue }
        // Swift's `setRating(&history, …)` changes the history in place and answers the stars stored.
        fun setRating(track: TrackID, stars: Int): Int {
            val (rated, stored) = setRating(history, track = track, stars = stars)
            history = rated
            return stored
        }
        assertEquals(listOf("five", "four", "three", "two", "one"), ids(SmartPlaylist.recentlyAdded))
        assertEquals(listOf("five", "four"), ids(SmartPlaylist.recentlyAdded, limit = 2))
        assertEquals(listOf("one", "three"), ids(SmartPlaylist.mostPlayed))
        assertEquals(listOf("one", "three"), ids(SmartPlaylist.recentlyPlayed))
        assertEquals(listOf("two", "four", "five"), ids(SmartPlaylist.unplayed))
        assertEquals(listOf("two", "four"), ids(SmartPlaylist.lossless))

        assertTrue(ids(SmartPlaylist.topRated).isEmpty())
        assertEquals(4, setRating(tracks[3].id, stars = 4))
        assertEquals(5, setRating(tracks[0].id, stars = 9), "stars stop at five")
        assertEquals(3, setRating(tracks[1].id, stars = 3))
        assertEquals(listOf("one", "four"), ids(SmartPlaylist.topRated))
        assertEquals(2, history["one"]?.plays, "rating a track leaves its play count alone")
        assertEquals(0, setRating(tracks[3].id, stars = -2))
        assertEquals(listOf("one"), ids(SmartPlaylist.topRated))
        val legacy = runCatching { storedJson.decodeFromString<PlayHistory>("""{"one":{"plays":3,"lastPlayedMillis":7}}""") }.getOrNull()
        assertEquals(PlayRecord(plays = 3, lastPlayedMillis = 7, rating = 0), legacy?.get("one"))

        val mix = ids(SmartPlaylist.todaysMix)
        assertEquals(setOf("one", "two", "three", "four", "five"), mix.toSet())
        assertEquals(mix, ids(SmartPlaylist.todaysMix), "the mix does not reshuffle during the day")
        assertTrue((20_001L..20_012L).any { ids(SmartPlaylist.todaysMix, day = it) != mix }, "and it changes on other days")
        val artists = smartPlaylist(SmartPlaylist.todaysMix, tracks = tracks, history = history, day = 20_000).map { it.artist }
        assertFalse(artists.zip(artists.drop(1)).any { (a, b) -> a == b }, "no artist twice in a row: $artists")
        assertTrue(smartPlaylist(SmartPlaylist.todaysMix, tracks = emptyList(), history = emptyMap(), day = 1).isEmpty())
        assertEquals(listOf("Today's Mix", "Recently Added", "Most Played", "Recently Played", "Unplayed", "Lossless", "Top Rated", "Forgotten Favorites"), SmartPlaylist.entries.map { it.title })
    }

    @Test fun testCoverAndArtistLookupUseOnlyConfidentMatches() {
        val cover = assertNotNull(coverLookupURL(artist = "Relay \"Desk\"", album = "Low Tide"))
        assertEquals("musicbrainz.org", WebAddress.url(cover)?.urlHost)
        assertEquals("/ws/2/release-group", WebAddress.url(cover)?.urlPath)
        val query = assertNotNull(queryValue(cover, "query"))
        assertEquals("releasegroup:\"Low Tide\" AND artist:\"Relay  Desk \"", query)
        assertNull(coverLookupURL(artist = "Anyone", album = "  "))
        assertNull(artistLookupURL(name = ""))

        val groups = """{"release-groups":[{"id":"0d1f9d2c-aaaa-4bbb-8ccc-1234567890ab","score":71},{"id":"11111111-2222-4333-8444-555555555555","score":100}]}""".toByteArray(Charsets.UTF_8)
        val id = assertNotNull(parseReleaseGroupID(groups))
        assertEquals("11111111-2222-4333-8444-555555555555", id)
        assertEquals("https://coverartarchive.org/release-group/11111111-2222-4333-8444-555555555555/front-500", coverImageURL(releaseGroup = id))
        assertNull(coverImageURL(releaseGroup = "../etc"))
        assertNull(parseReleaseGroupID("""{"release-groups":[{"id":"x","score":60}]}""".toByteArray(Charsets.UTF_8)))
        assertNull(parseReleaseGroupID("oops".toByteArray(Charsets.UTF_8)))

        val artists = """
            {"artists":[{"name":"Relay Desk","score":100,"type":"Group","area":{"name":"Norway"},"disambiguation":"ambient duo",
              "life-span":{"begin":"2009-04-01","end":null},
              "tags":[{"name":"ambient","count":7},{"name":"seen live","count":0},{"name":"drone","count":3}]}]}
        """.trimIndent().toByteArray(Charsets.UTF_8)
        assertEquals(ArtistInfo(name = "Relay Desk", kind = "Group", area = "Norway", began = "2009", ended = "", note = "ambient duo", tags = listOf("ambient", "drone")), parseArtistInfo(artists))
        assertNull(parseArtistInfo("""{"artists":[{"name":"Someone Else","score":40}]}""".toByteArray(Charsets.UTF_8)))

        assertEquals(coverCacheKey(artist = "senor ambar", album = "low tide"), coverCacheKey(artist = "Señor Ámbar", album = "Low  Tide!"))
        assertNotEquals(coverCacheKey(artist = "a", album = "b c"), coverCacheKey(artist = "a b", album = "c"))
    }

    @Test fun testNextcloudFilesAreNamedByTheAccountsIDNotTheNameSignedInWith() {
        val server = assertNotNull(cloudServerURL("example.org/nextcloud"))
        assertEquals("https://example.org/nextcloud/ocs/v1.php/cloud/user?format=json", cloudUserURL(server = server))

        // Signed in with an email address, the account's id is something else.
        val reply = """{"ocs":{"meta":{"status":"ok","statuscode":100,"message":"OK"},"data":{"id":"mira","display-name":"Mira","email":"mira@example.org"}}}""".toByteArray(Charsets.UTF_8)
        assertEquals("mira", parseCloudUserID(reply))
        var account = CloudAccount(server = server, user = "mira@example.org", appPassword = "abc-def")
        assertEquals(
            "https://example.org/nextcloud/remote.php/dav/files/mira@example.org/Music",
            cloudFilesURL(account = account, path = "Music"),
            "the name signed in with stands in until the id is known",
        )
        account = account.copy(userID = parseCloudUserID(reply))
        assertEquals("https://example.org/nextcloud/remote.php/dav/files/mira/Music", cloudFilesURL(account = account, path = "Music"))
        assertEquals(
            "Basic " + Base64.getEncoder().encodeToString("mira@example.org:abc-def".toByteArray(Charsets.UTF_8)),
            account.authorization,
            "requests still sign in with the name the listener used",
        )

        // An id with a space is encoded in the address like any other part.
        val spaced = CloudAccount(server = server, user = "cn=Mira Lund", appPassword = "x", userID = "Mira Lund")
        assertEquals("https://example.org/nextcloud/remote.php/dav/files/Mira%20Lund", cloudFilesURL(account = spaced, path = ""))

        // Answers that are not an account, or an id that could leave the folder, are not used.
        assertNull(parseCloudUserID("""{"ocs":{"meta":{"status":"failure","statuscode":997},"data":[]}}""".toByteArray(Charsets.UTF_8)))
        assertNull(parseCloudUserID("""{"ocs":{"meta":{"status":"failure"},"data":{"id":"mira"}}}""".toByteArray(Charsets.UTF_8)))
        assertNull(parseCloudUserID("""{"ocs":{"data":{"id":""}}}""".toByteArray(Charsets.UTF_8)))
        assertNull(parseCloudUserID("""{"ocs":{"data":{"id":"../admin"}}}""".toByteArray(Charsets.UTF_8)))
        assertNull(parseCloudUserID("""{"ocs":{"data":{"id":".."}}}""".toByteArray(Charsets.UTF_8)))
        assertNull(parseCloudUserID("""{"ocs":{"data":{"id":7}}}""".toByteArray(Charsets.UTF_8)))
        assertNull(parseCloudUserID("<html>sign in</html>".toByteArray(Charsets.UTF_8)))
        assertEquals("mira", parseCloudUserID("""{"ocs":{"data":{"id":"mira"}}}""".toByteArray(Charsets.UTF_8)), "an answer without its status still names the account")

        // An account kept before the id was asked for still opens, with no id.
        val kept = """{"server":"https://example.org/nextcloud","user":"mira@example.org","appPassword":"abc-def"}"""
        val opened = storedJson.decodeFromString(CloudAccount.serializer(), kept)
        assertNull(opened.userID)
        assertEquals("mira@example.org", opened.filesUser)
        val again = storedJson.decodeFromString(CloudAccount.serializer(), storedJson.encodeToString(CloudAccount.serializer(), account))
        assertEquals(account, again)
    }

    @Test fun testNextcloudAddressesSignInAndListing() {
        assertEquals("https://cloud.example.org", cloudServerURL(" cloud.example.org/ "))
        assertEquals("https://example.org/nextcloud", cloudServerURL("https://example.org/nextcloud/index.php/login"))
        assertEquals("https://example.org", cloudServerURL("https://someone:secret@example.org/?x=1"))
        assertNull(cloudServerURL("http://cloud.example.org"), "the app password must not travel over plain HTTP")
        assertNull(cloudServerURL("   "))

        val server = assertNotNull(cloudServerURL("example.org/nextcloud"))
        assertEquals("https://example.org/nextcloud/index.php/login/v2", cloudLoginStartURL(server = server))
        val start = """{"poll":{"token":"tok123","endpoint":"https://example.org/nextcloud/index.php/login/v2/poll"},"login":"https://example.org/nextcloud/index.php/login/v2/flow/abc"}""".toByteArray(Charsets.UTF_8)
        val begun = assertNotNull(parseCloudLoginStart(start, server = server))
        assertEquals("tok123", begun.token)
        assertEquals("/nextcloud/index.php/login/v2/flow/abc", WebAddress.url(begun.login)?.urlPath)
        val elsewhere = """{"poll":{"token":"t","endpoint":"https://evil.example/poll"},"login":"https://example.org/x"}""".toByteArray(Charsets.UTF_8)
        assertNull(parseCloudLoginStart(elsewhere, server = server), "a reply that points at another host is refused")

        val done = """{"server":"https://example.org/nextcloud","loginName":"mira","appPassword":"abc-def"}""".toByteArray(Charsets.UTF_8)
        val account = assertNotNull(parseCloudLoginResult(done, server = server))
        assertEquals(CloudAccount(server = server, user = "mira", appPassword = "abc-def"), account)
        assertEquals("Basic " + Base64.getEncoder().encodeToString("mira:abc-def".toByteArray(Charsets.UTF_8)), account.authorization)
        val moved = """{"server":"https://other.example","loginName":"mira","appPassword":"abc-def"}""".toByteArray(Charsets.UTF_8)
        assertEquals(server, parseCloudLoginResult(moved, server = server)?.server, "credentials stay with the host that was asked")
        assertNull(parseCloudLoginResult("""{"server":"https://example.org","loginName":"","appPassword":""}""".toByteArray(Charsets.UTF_8), server = server))

        assertEquals(
            "https://example.org/nextcloud/remote.php/dav/files/mira/Music/Low%20Tide/01%20Harbour%20%231.flac",
            cloudFilesURL(account = account, path = "Music/Low Tide/../01 Harbour #1.flac"),
        )
        assertEquals("https://example.org/nextcloud/remote.php/dav/files/mira", cloudFilesURL(account = account, path = ""))

        val listing = """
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
        """.trimIndent()
        val items = parseCloudListing(listing.toByteArray(Charsets.UTF_8), account = account, path = "Music")
        assertEquals(listOf("Music/Low Tide", "Music/01 First.flac", "Music/02 Second.mp3"), items.map { it.path })
        assertEquals(listOf(true, false, false), items.map { it.isFolder })
        assertEquals(AudioFormat.flac, items[1].format)
        assertEquals(2048L, items[2].byteLength)
        assertEquals(1_794_211_200_000L, items[2].modifiedAtMillis)
        assertEquals("Low Tide", items[0].name)
        assertTrue(parseCloudListing("nope".toByteArray(Charsets.UTF_8), account = account, path = "Music").isEmpty())

        // The page for a folder, and the way back out of it.
        val track = sampleTrack(id = "a")
        var state = NavigationState(surface = Surface.player, page = Page.ImportMusic(index = 6), collection = CollectionKind.demo, selectedTrackID = track.id)
        // Adapted: the iPhone's "iTunes library" row is "Phone music" on Android, the phone's own music library.
        assertEquals(listOf("Add audio files", "Add folder", "Add from a link", "Free audiobooks", "Live & free music", "Phone music", "Accounts", "Open my collection"), menuRows(state.page, listOf(track), CollectionKind.demo, PlayerSettings()).map { it.title })
        state = reduce(state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.Accounts(index = 0), state.page)
        assertEquals("Nextcloud", Page.Cloud("", index = 0).title)
        assertEquals("Low Tide", Page.Cloud("Music/Low Tide", index = 3).title)
        assertEquals(Page.Cloud("Music", index = 1), Page.Cloud("Music", index = 3).replacingIndex(1))
        assertEquals(Page.ImportMusic(index = 6), reduce(state, NavCommand.Menu, listOf(track)).state.page)
    }

    @Test fun testPlaybackOfOwnedFilesPauseSeekSkipAndRestore() {
        val engine = ManualEngine()
        val controller = PlaybackController(engine)
        val mp3 = fileAddress(File(Fixture.audio, "glass.mp3"))
        val flac = fileAddress(File(Fixture.audio, "orbit.flac"))
        val glass = sampleTrack(id = "g", title = "glass")
        val orbit = sampleTrack(id = "o", title = "orbit", album = "Soft Relay").copy(format = AudioFormat.flac)
        controller.play(glass, url = mp3, collection = CollectionKind.owned)
        assertEquals(mp3, engine.loadedURL)
        assertTrue(engine.isPlaying)
        assertContentEquals(contents(mp3), contents(engine.loadedURL!!))
        controller.pause()
        assertFalse(engine.isPlaying)
        assertEquals(false, controller.checkpoint?.wasPlaying)
        controller.toggle()
        assertTrue(engine.isPlaying)
        controller.seekBy(4.0)
        assertEquals(4.0, engine.position)
        controller.skip(delta = -1, tracks = listOf(glass, orbit)) { if (it.id == glass.id) mp3 else flac }
        assertEquals(0.0, engine.position)
        assertEquals(mp3, engine.loadedURL)
        engine.position = 1.0
        controller.skip(delta = 1, tracks = listOf(glass, orbit)) { if (it.id == glass.id) mp3 else flac }
        assertEquals(flac, engine.loadedURL)
        assertContentEquals(contents(engine.loadedURL!!), contents(flac))
        assertTrue(engine.isPlaying)
        controller.advanceAfterEnd(tracks = listOf(glass, orbit), url = { if (it.id == glass.id) mp3 else flac })
        assertFalse(engine.isPlaying)
        val saved = assertNotNull(controller.checkpoint)
        val restoredEngine = ManualEngine()
        val restored = PlaybackController(restoredEngine)
        restored.restore(
            PlaybackCheckpoint(collection = CollectionKind.owned, trackID = orbit.id, position = 9.0, wasPlaying = true),
            track = orbit,
            url = flac,
        )
        assertFalse(restoredEngine.isPlaying)
        assertEquals(9.0, restoredEngine.position)
        assertEquals(true, restored.checkpoint?.wasPlaying)
        assertEquals(orbit.id, restored.track?.id)
        val info = nowPlayingInfo(track = orbit, position = 9.0, duration = 20.43, playing = false)
        assertEquals("orbit", info.title)
        assertEquals(0.0, info.rate)
        assertEquals(orbit.id, saved.trackID)
    }

    @Test fun testLibrarySongPlaysAndSettingsCyclesTheShellControls() {
        val first = sampleTrack(id = "owned-1", title = "Glass Hours")
        val second = sampleTrack(id = "owned-2", title = "Cold Inlet")
        val library = NavigationState(
            surface = Surface.library,
            page = Page.Home(index = 0),
            collection = CollectionKind.owned,
            selectedTrackID = null,
        )
        val played = reduce(library, NavCommand.Play(first.id), listOf(first, second))
        assertEquals(Surface.player, played.state.surface)
        assertEquals(Page.NowPlaying(seekMode = false), played.state.page)
        assertEquals(first.id, played.state.selectedTrackID)
        assertEquals(TransportRequest.Play(first.id), played.effect.transport)
        assertEquals(listOf<Page>(Page.Home(index = 0)), played.state.backStack)

        val again = reduce(played.state, NavCommand.Play(second.id), listOf(first, second))
        assertEquals(Page.NowPlaying(seekMode = false), again.state.page)
        assertEquals(played.state.backStack, again.state.backStack)
        assertEquals(second.id, again.state.selectedTrackID)
        assertEquals(TransportRequest.Play(second.id), again.effect.transport)

        val opened = reduce(again.state, NavCommand.OpenSettings, listOf(first, second))
        assertEquals(Surface.player, opened.state.surface)
        assertEquals(Page.Settings(index = 0), opened.state.page)
        val rows = menuRows(
            opened.state.page,
            listOf(first, second),
            CollectionKind.owned,
            opened.state.settings,
        )
        assertEquals(listOf("Shuffle", "Repeat", "Sound", "Look", "Podcasts & Books", "Accounts", "Storage", "Advanced", "About"), rows.map { it.title })
        assertEquals(listOf("Off", "Off", "›", "›", "›", "›", "›", "›", "›"), rows.map { it.hint })

        // Settings › Look, by way of its row, and back out of it.
        val lookPage = reduce(opened.state.copy(page = Page.Settings(index = 3)), NavCommand.Select, listOf(first, second)).state
        assertEquals(Page.SettingsGroup(SettingsGroup.look, index = 0), lookPage.page)
        assertEquals("Look", lookPage.page.title)
        assertEquals(Page.Settings(index = 3), reduce(lookPage, NavCommand.Menu, listOf(first, second)).state.page)
        val looks = menuRows(lookPage.page, emptyList(), CollectionKind.owned, lookPage.settings)
        assertEquals(listOf("Shell", "Shell material", "LCD accent", "Wheel tint", "Night dim", "Position", "App icon"), looks.map { it.title })
        assertEquals(listOf("Atomic violet", "Transparent", "Blue", "Original black", "Off", "Centered", "›"), looks.map { it.hint })
        val sounds = menuRows(Page.SettingsGroup(SettingsGroup.sound, index = 0), emptyList(), CollectionKind.owned, lookPage.settings)
        assertEquals(listOf("EQ", "Sound Check", "Click sound", "Haptics", "Haptic strength"), sounds.map { it.title })
        assertEquals(listOf("Off", "Off", "Off", "On", "Medium"), sounds.map { it.hint })

        val wheelRow = lookPage.copy(page = Page.SettingsGroup(SettingsGroup.look, index = 3))
        val carbon = reduce(wheelRow, NavCommand.Select, listOf(first, second))
        assertEquals(WheelTint.carbon, carbon.state.settings.wheel)
        assertEquals(Page.SettingsGroup(SettingsGroup.look, index = 3), carbon.state.page)

        val materialRow = carbon.state.copy(page = Page.SettingsGroup(SettingsGroup.look, index = 1))
        val metal = reduce(materialRow, NavCommand.Select, listOf(first, second))
        assertEquals(ShellMaterial.metal, metal.state.settings.material)
        val metalRows = menuRows(metal.state.page, listOf(first, second), CollectionKind.owned, metal.state.settings)
        assertEquals(listOf("Violet", "Metal"), metalRows.map { it.hint }.subList(0, 2))
        assertEquals(listOf("Violet", "Black", "Green", "Blue", "Orange", "Pink", "Silver"), ShellFinish.entries.map { it.title(ShellMaterial.metal) })
        assertEquals(listOf("Atomic violet", "Clear smoke", "Glacier", "Cobalt", "Ember", "Rose", "Bone"), ShellFinish.entries.map { it.title(ShellMaterial.clear) })
        assertEquals(ShellMaterial.clear, reduce(metal.state, NavCommand.Select, listOf(first, second)).state.settings.material)

        var shellRow = carbon.state.copy(page = Page.SettingsGroup(SettingsGroup.look, index = 0))
        val finishes = mutableListOf<ShellFinish>()
        repeat(ShellFinish.entries.size) {
            shellRow = reduce(shellRow, NavCommand.Select, listOf(first, second)).state
            finishes += shellRow.settings.shell
        }
        assertEquals(listOf(ShellFinish.smoke, ShellFinish.glacier, ShellFinish.cobalt, ShellFinish.ember, ShellFinish.rose, ShellFinish.bone, ShellFinish.violet), finishes)

        var accentRow = carbon.state.copy(page = Page.SettingsGroup(SettingsGroup.look, index = 2))
        val accents = mutableListOf<LCDAccent>()
        repeat(LCDAccent.entries.size) {
            accentRow = reduce(accentRow, NavCommand.Select, listOf(first, second)).state
            accents += accentRow.settings.lcd
        }
        assertEquals(listOf(LCDAccent.violet, LCDAccent.green, LCDAccent.pink, LCDAccent.blue), accents)
        assertEquals(listOf("Blue", "Violet", "Green", "Pink"), LCDAccent.entries.map { it.title })

        var dimRow = carbon.state.copy(page = Page.SettingsGroup(SettingsGroup.look, index = 4))
        val modes = mutableListOf<DimMode>()
        repeat(DimMode.entries.size) {
            dimRow = reduce(dimRow, NavCommand.Select, listOf(first, second)).state
            modes += dimRow.settings.dim
        }
        assertEquals(listOf(DimMode.on, DimMode.auto, DimMode.off), modes)

        val positionRow = carbon.state.copy(page = Page.SettingsGroup(SettingsGroup.look, index = 5))
        assertTrue(reduce(positionRow, NavCommand.Select, listOf(first, second)).state.settings.lowered)

        val aboutRow = carbon.state.copy(page = Page.Settings(index = 8))
        val about = reduce(aboutRow, NavCommand.Select, listOf(first, second)).state
        assertEquals(Page.About, about.page)
        assertEquals(Page.Settings(index = 8), reduce(about, NavCommand.Menu, listOf(first, second)).state.page)

        val iconRow = carbon.state.copy(page = Page.SettingsGroup(SettingsGroup.look, index = 6))
        val icons = reduce(iconRow, NavCommand.Select, listOf(first, second)).state
        assertEquals(Page.Icons(index = 0), icons.page)
        assertEquals("App icon", icons.page.title)
        assertEquals(Page.Icons(index = 4), Page.Icons(index = 0).replacingIndex(4))
        assertEquals(Page.SettingsGroup(SettingsGroup.look, index = 6), reduce(icons, NavCommand.Menu, listOf(first, second)).state.page)

        val advancedRow = carbon.state.copy(page = Page.Settings(index = 7))
        val advanced = reduce(advancedRow, NavCommand.Select, listOf(first, second)).state
        assertEquals(Page.Advanced(index = 0), advanced.page)
        assertEquals("Advanced", advanced.page.title)
        assertEquals(Page.Advanced(index = 2), Page.Advanced(index = 0).replacingIndex(2))
        assertEquals(2, Page.Advanced(index = 2).index)
        assertEquals(Page.Settings(index = 7), reduce(advanced, NavCommand.Menu, listOf(first, second)).state.page)

        var strengthRow = carbon.state.copy(page = Page.SettingsGroup(SettingsGroup.sound, index = 4))
        strengthRow = strengthRow.copy(settings = strengthRow.settings.copy(haptics = false))
        val strengths = mutableListOf<HapticStrength>()
        repeat(HapticStrength.entries.size) {
            val step = reduce(strengthRow, NavCommand.Select, listOf(first, second))
            assertEquals(HapticCue.centerPress, step.effect.feedback.haptic, "the new strength is felt even with haptics off")
            strengthRow = step.state
            strengths += strengthRow.settings.hapticStrength
        }
        assertEquals(listOf(HapticStrength.strong, HapticStrength.light, HapticStrength.medium), strengths)
        assertEquals(listOf(0.5, 0.78, 1.0), HapticStrength.entries.map { it.scale })
        assertTrue(HapticStrength.light.scale < HapticStrength.medium.scale)

        val old = """{"shell":"smoke","haptics":false}"""
        val decoded = runCatching { storedJson.decodeFromString<PlayerSettings>(old) }.getOrNull()
        assertEquals(DimMode.off, decoded?.dim)
        assertEquals(HapticStrength.medium, decoded?.hapticStrength)
        assertEquals(false, decoded?.lowered)
        assertEquals(ShellMaterial.clear, decoded?.material)
        assertEquals(false, decoded?.lookup)
        assertEquals(AudiobookSpeed.x1_0, decoded?.podcastSpeed)
        assertEquals(true, decoded?.smartRewind)
        assertEquals(AutoDownload.off, decoded?.autoDownload)
        assertEquals(false, decoded?.removeHeard)

        val lcdRow = carbon.state.copy(page = Page.SettingsGroup(SettingsGroup.look, index = 2))
        val violet = reduce(lcdRow, NavCommand.Select, listOf(first, second))
        assertEquals(LCDAccent.violet, violet.state.settings.lcd)
        assertEquals(WheelTint.carbon, violet.state.settings.wheel)

        val seek = reduce(
            NavigationState(
                surface = Surface.player,
                page = Page.NowPlaying(seekMode = false),
                collection = CollectionKind.owned,
                selectedTrackID = second.id,
                settings = violet.state.settings,
            ),
            NavCommand.Wheel(1),
            listOf(first, second),
        )
        assertEquals(TransportRequest.Seek(by = 2.0), seek.effect.transport)
    }
}

/** Swift's `URL(fileURLWithPath:)`, as the address the engine is given: `file:///…`. */
private fun fileAddress(file: File): String = file.toPath().toUri().toString()

/** Swift's `Data(contentsOf:)` for a `file:` address. */
private fun contents(address: String): ByteArray = File(URI(address)).readBytes()

/** `URLComponents(url:resolvingAgainstBaseURL:).queryItems`: the first item's value by that name, percent-decoded. */
private fun queryValue(address: String, name: String): String? {
    val query = WebAddress.url(address)?.query ?: return null
    for (item in query.split("&")) {
        val equals = item.indexOf('=')
        val key = if (equals < 0) item else item.substring(0, equals)
        if (WebAddress.percentDecode(key) != name) continue
        return if (equals < 0) null else WebAddress.percentDecode(item.substring(equals + 1))
    }
    return null
}
