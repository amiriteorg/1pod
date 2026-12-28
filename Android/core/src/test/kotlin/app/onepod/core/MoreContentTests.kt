package app.onepod.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/MoreContentTests.swift.

/**
 * Links, lists from other players, LibriVox, the Internet Archive and the radio directory; then
 * what goes by itself: mixes from one song, the newest episodes, rewinding, and storage.
 */
class MoreContentTests {
    // MARK: Links

    @Test fun testAnAddressIsReadTheWayPeoplePasteOne() {
        assertEquals("https://example.org/feed.xml", typedLink("example.org/feed.xml")?.url)
        assertEquals("https://example.org/feed", typedLink(" http://example.org/feed ")?.url)
        assertEquals("https://example.org/a", typedLink("feed://example.org/a")?.url)
        assertEquals("https://example.org/a", typedLink("feed:https://example.org/a")?.url)
        val secret = typedLink("https://sam:pa%20ss@example.org/private?x=1#top")
        assertEquals("https://example.org/private?x=1", secret?.url)
        assertEquals("sam", secret?.login?.user)
        assertEquals("Basic c2FtOnB3", FeedLogin(user = "sam", password = "pw").authorization)
        for (nonsense in listOf("", "hello", "two words.org", "ftp://example.org/a", "file:///etc/passwd", "javascript:alert(1)", "https://.org")) {
            assertNull(typedLink(nonsense), nonsense)
        }
    }

    @Test fun testALinkIsToldByWhatItAnswers() {
        fun kind(url: String, type: String?, length: Long?, head: String = "", radio: Boolean = false): LinkKind =
            linkKind(url, contentType = type, byteLength = length, isRadio = radio, head = head.toByteArray())
        assertEquals(LinkKind.feed, kind("https://a.org/feed", "text/xml; charset=utf-8", 900, "<?xml version=\"1.0\"?><rss version=\"2.0\">"))
        assertEquals(LinkKind.showList, kind("https://a.org/list.opml", "application/octet-stream", 900, "<?xml?><opml version=\"2.0\">"))
        assertEquals(LinkKind.audio, kind("https://a.org/song.mp3", "audio/mpeg", 4_000_000, "ID3"))
        assertEquals(LinkKind.audio, kind("https://a.org/download?id=3", "audio/mpeg", 4_000_000))
        assertEquals(LinkKind.station, kind("https://a.org/live", "audio/mpeg", null))
        assertEquals(LinkKind.station, kind("https://a.org/live.mp3", "audio/mpeg", null, radio = true))
        assertEquals(LinkKind.station, kind("https://a.org/live.pls", "audio/x-scpls", 90, "[playlist]"))
        assertEquals(LinkKind.other, kind("https://a.org/", "text/html", 4000, "<!doctype html><html>"))
        assertEquals(LinkKind.other, kind("https://a.org/a.pdf", "application/pdf", 4000))
        assertEquals("My Song.mp3", linkFileName("https://a.org/My%20Song.MP3?x=1", contentType = null))
        assertEquals("a-b-c.flac", linkFileName("https://a.org/a%2Fb%3Ac.flac", contentType = null)) // Added: as Foundation reads it.
        assertEquals("get.flac", linkFileName("https://a.org/get/", contentType = "audio/flac"))
        assertEquals("a.org.mp3", linkFileName("https://a.org", contentType = "audio/mpeg"))
    }

    @Test fun testAStationListNamesItsStation() {
        fun name(text: String): String? = stationListName(text.toByteArray())
        assertEquals("SomaFM: Groove Salad", name("[playlist]\r\nnumberofentries=2\r\nFile1=https://a.org/s\r\nTitle1=SomaFM: Groove Salad (#1): Chilled beats.\r\nLength1=-1"))
        assertEquals("Night Jazz", name("[playlist]\nTitle1=(#1 - 100/2000) Night Jazz\n"))
        assertEquals("Radio Nord", name("#EXTM3U\n#EXTINF:-1 tvg-id=\"x\",Radio Nord\nhttps://a.org/s"))
        // The parts of a broadcast have lengths, and are no names.
        assertNull(name("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,part\n1.ts"))
        assertNull(name("[playlist]\nTitle1= \n"))
    }

    @Test fun testAShowIsFoundFromItsPage() {
        val page = "<!doctype html><html><head><LINK rel='stylesheet' href='a.css'><link title=\"Show\" type=\"application/rss+xml\" rel=\"alternate\" href=\"/feed?a=1&amp;b=2\"/></head>".toByteArray()
        assertEquals("https://show.org/feed?a=1&b=2", feedLink(page, at = "https://show.org/about/"))
        assertNull(feedLink("<html><link rel=icon href=a>".toByteArray(), at = "https://show.org"))
        assertNull(feedLink("<link type='application/rss+xml' href='javascript:x'><link".toByteArray(), at = "https://show.org"))
        assertEquals("https://itunes.apple.com/lookup?id=1200361736&entity=podcast", sharedShowURL("https://podcasts.apple.com/us/podcast/a-show/id1200361736?i=1000"))
        for (other in listOf("https://podcasts.apple.com/us/browse", "https://example.org/podcast/id12", "https://podcasts.apple.com/us/podcast/idx1")) {
            assertNull(sharedShowURL(other), other)
        }
    }

    /** Android only: Foundation works out an address beside the page's own, and here `Links.kt` does. The answers are RFC 3986's, 5.4. */
    @Test fun testAFeedsAddressIsReadFromWhereThePageIs() {
        fun found(href: String, at: String = "https://a.org/b/c/d?q"): String? = feedLink("<link type='application/rss+xml' href='$href'>".toByteArray(), at = at)
        for ((href, address) in listOf(
            "g" to "b/c/g", "./g" to "b/c/g", "g/" to "b/c/g/", "/g" to "g", "?y" to "b/c/d?y", "g?y" to "b/c/g?y", "#s" to "b/c/d?q#s", "g#s" to "b/c/g#s",
            "." to "b/c/", "./" to "b/c/", ".." to "b/", "../g" to "b/g", "../.." to "", "../../g" to "g", "../../../g" to "g", "/./g" to "g", "/../g" to "g",
        )) {
            assertEquals("https://a.org/$address", found(href), href)
        }
        assertEquals("https://g.org/x", found("//g.org/x"))
        assertEquals("https://g.org/x", found("http://g.org/x"))
        assertEquals("https://a.org/feed.xml", found("feed.xml", at = "https://a.org"))
        assertEquals("https://a.org:8443/feed.xml", found("feed.xml", at = "https://a.org:8443?x"))
        assertNull(found("mailto:a@b.org"))
    }

    @Test fun testPodcastListsGoOutAndComeBack() {
        val shows = listOf(PodcastShow(feed = "https://a.org/f?x=1&y=2", title = "Salt & \"Sea\"", author = ""), PodcastShow(feed = "https://b.org/f", title = "B", author = ""))
        assertEquals(shows.map { it.feed }, parseShowList(showList(shows)).map { it.feed })
        assertEquals(shows.map { it.title }, parseShowList(showList(shows)).map { it.title })
        val nested = """
        <?xml version="1.0"?><opml version="1.0"><body><outline text="feeds">
        <outline type="rss" text="One" xmlUrl="http://one.org/rss"/><outline type="rss" text="Again" xmlUrl="https://one.org/rss"/>
        <outline type="rss" xmlUrl="https://two.org/rss"/><outline type="rss" text="Mine" xmlUrl="https://me:pw@three.org/rss"/><outline text="No feed"/>
        </outline></body></opml>
        """.trimIndent().toByteArray()
        assertEquals(listOf("One", "two.org"), parseShowList(nested).map { it.title })
        assertEquals("https://one.org/rss", parseShowList(nested).firstOrNull()?.feed)
        assertTrue(parseShowList("not xml".toByteArray()).isEmpty())
    }

    @Test fun testAPlaylistFileFindsItsSongsInTheLibrary() {
        val file = "\uFEFF#EXTM3U\r\n#EXTINF:123,Ada - One\r\nC:\\Music\\Ada\\Tides\\One.flac\r\nMusic/Ben/Tides/One.mp3\r\nhttps://a.org/live\r\nMissing.mp3\r\nfile:///Users/x/Ada/Tides/Two%20.mp3\r\n".toByteArray()
        val paths = parsePlaylistFile(file)
        assertEquals(4, paths.size)
        assertEquals("C:/Music/Ada/Tides/One.flac", paths[0])
        assertTrue(parsePlaylistFile("#EXTM3U\n#EXT-X-VERSION:3\nseg0.ts\n".toByteArray()).isEmpty())
        fun song(id: String, path: String): Track = sampleTrack(id = id).copy(relativePath = path)
        val library = listOf(song("b", "Ben/Tides/One.mp3"), song("a", "Ada/Tides/One.m4a"), song("t", "Ada/Tides/Two .mp3"))
        assertEquals(listOf("a", "b", "t"), playlistSongs(paths, library).map { it.rawValue })
    }

    // MARK: Internet Archive

    /** An address's query, percent-decoded, as `URL.query(percentEncoded: false)`. */
    private fun query(address: String?): String = address?.let { WebAddress.url(it)?.query }?.let { WebAddress.percentDecode(it) } ?: ""

    @Test fun testTheArchiveIsAskedForItsTwoShelvesOnly() {
        val books = assertNotNull(archiveListURL(ArchiveShelf.books, term = "Moby-Dick: \"whale\" OR (x)"))
        assertEquals("archive.org", WebAddress.url(books)?.urlHost)
        val query = query(books).split("&").first { it.startsWith("q=") }.drop(2)
        assertTrue(query.startsWith("collection:librivoxaudio"))
        assertTrue(query.contains("AND (title:(moby) OR creator:(moby) OR subject:(moby)) AND (title:(dick)"), query)
        assertTrue(query.endsWith("(title:(or) OR creator:(or) OR subject:(or)) AND (title:(x) OR creator:(x) OR subject:(x))"), query)
        fun words(term: String): String = query(archiveListURL(ArchiveShelf.books, term = term))
        assertTrue(words("gullivers trav").contains("title:(gullivers OR \"gulliver's\")"))
        assertTrue(words("gullivers trav").contains("title:(trav OR trav*)"), "the word still being typed")
        assertTrue(words("O\u2019Brien").contains("creator:(obrien OR \"o'brien\" OR obrien*)"))
        assertTrue(words("Brontë").contains("title:(bronte OR bronte*)"), "without its accent")
        assertNull(archiveListURL(ArchiveShelf.books, term = "' '"))
        assertNull(archiveListURL(ArchiveShelf.books, term = "\"()"))
        assertTrue(assertNotNull(archiveListURL(ArchiveShelf.music)).contains("stream_only"))

        val list = parseArchiveList("""{"response":{"numFound":2,"docs":[{"identifier":"moby_dick_librivox","title":"Moby Dick","creator":["Herman Melville","Other"]},{"identifier":"bad/../id","title":"x"},{"identifier":"gd77","title":"Live &amp; Loud","creator":"Band"}]}}""".toByteArray())
        assertEquals(listOf("moby_dick_librivox", "gd77"), list?.map { it.id })
        assertEquals("Herman Melville", list?.firstOrNull()?.creator)
        assertEquals("Live & Loud", list?.lastOrNull()?.title)
        assertNull(parseArchiveList("<html>".toByteArray()))
    }

    @Test fun testABookIsOneFormatInOrderAndIsFiledAsABook() {
        val reply = """
        {"files":[
         {"name":"tide_10_64kb.mp3","format":"64Kbps MP3","title":"Chapter 10","length":"60.5","size":"10"},
         {"name":"tide_02_64kb.mp3","format":"64Kbps MP3","title":"Chapter 2","length":"27:50","size":"9"},
         {"name":"tide_02.mp3","format":"128Kbps MP3","length":"1670.63","size":"20"},
         {"name":"secret.mp3","format":"64Kbps MP3","private":"true"},
         {"name":"cover.jpg","format":"JPEG"}]}
        """.trimIndent().toByteArray()
        val files = assertNotNull(parseArchiveFiles(reply, ArchiveShelf.books))
        assertEquals(listOf("Chapter 2", "Chapter 10"), files.map { it.title })
        assertEquals(listOf(1, 2), files.map { it.number })
        assertEquals(1670, files[0].seconds)
        assertEquals(listOf("tide_02.mp3"), parseArchiveFiles(reply, ArchiveShelf.music)?.map { it.name }, "music is taken in the better format")
        assertEquals(emptyList(), parseArchiveFiles("""{"files":[]}""".toByteArray(), ArchiveShelf.music))
        assertEquals("https://archive.org/download/tide/cover.jpg", archivePictureURL("tide", reply))
        val pictures = """{"files":[{"name":"wave.png","format":"PNG","size":"9"},{"name":"big.jpg","format":"JPEG","size":"99"},{"name":"own.jpg","format":"Item Image","size":"5"}]}""".toByteArray()
        assertEquals("own.jpg", archivePictureURL("tide", pictures)?.substringAfterLast('/'))
        assertNull(archivePictureURL("tide", """{"files":[{"name":"wave.png","format":"PNG"}]}""".toByteArray()))
        assertFalse(isArchiveCover(width = 180, height = 45), "a drawing of the sound")
        assertTrue(isArchiveCover(width = 180, height = 130) && isArchiveCover(width = 180, height = 257))
        assertFalse(isArchiveCover(width = 0, height = 0))
        val item = ArchiveItem(id = "tide_librivox", title = "The Tide", creator = "Ada Reef")
        assertEquals("https://archive.org/download/tide_librivox/tide_02_64kb.mp3", archiveFileURL(item.id, files[0]))
        assertNull(archiveFileURL(item.id, ArchiveFile(name = "../x.mp3", title = "", number = 1, seconds = 0, byteLength = 0)))
        assertTrue(archiveLibraryPath(item, files[0], ArchiveShelf.books).startsWith("Audiobooks/Ada Reef/The Tide/"))
        assertFalse(archiveLibraryPath(item, files[0], ArchiveShelf.music).startsWith("Audiobooks/"))
        assertEquals("The Tide", archiveTags(item, files[1], ArchiveShelf.books).album)
    }

    // MARK: Radio

    @Test fun testTheRadioDirectoryAndTheStationsKept() {
        assertTrue(assertNotNull(radioListURL(RadioList.Genre("Hip Hop"))).contains("tag=hip%20hop"))
        assertTrue(assertNotNull(radioListURL(RadioList.Country("ch"))).contains("countrycode=CH"))
        assertEquals("Switzerland", RadioList.Country("CH").title)
        assertEquals(2, radioSearchURLs(term = " jazz ").size)
        assertTrue(radioSearchURLs(term = "  ").isEmpty())
        val stations = assertNotNull(
            parseRadioStations(
                """
                [{"stationuuid":"u1","name":" Night \n Jazz ","url":"http://n.org/s","url_resolved":"https://n.org/s","countrycode":"no","bitrate":128},
                 {"stationuuid":"u2","name":"Night Jazz","url_resolved":"https://n.org/other"},
                 {"stationuuid":"u3","name":"Plain","url":"http://p.org/s"},{"stationuuid":"u4","name":"","url":"https://q.org/s"}]
                """.trimIndent().toByteArray(),
            ),
        )
        assertEquals(listOf("Night Jazz"), stations.map { it.name })
        assertEquals("NO", stations[0].country)
        assertNull(parseRadioStations("{}".toByteArray()))
        var kept = SavedStations()
        kept = kept.save(ServerStation(id = "z", name = "Zebra", address = "https://z.org/s", cover = "c"))
        kept = kept.save(stations[0])
        kept = kept.save(stations[0])
        assertEquals(listOf("Night Jazz", "Zebra"), kept.stations.map { it.name })
        assertNull(kept.stations[1].cover)
        assertTrue(kept.holds(stations[0]))
        assertEquals(kept, storedJson.decodeFromString(SavedStations.serializer(), storedJson.encodeToString(SavedStations.serializer(), kept)))
        kept = kept.remove(stations[0])
        assertFalse(kept.holds(stations[0]))
    }

    // MARK: What goes by itself

    @Test fun testAMixFromOneSong() {
        fun song(id: String, artist: String, genre: String?): Track = sampleTrack(id = id, title = id, album = artist, artist = artist).copy(genre = genre ?: "")
        var library = (0 until 40).map { song("jazz$it", "J${it % 8}", "Jazz") } + (0 until 40).map { song("metal$it", "M${it % 8}", "Metal") }
        val seed = library[0]
        val mix = similarSongs(seed, library, emptyMap(), day = 20_000)
        assertEquals(seed.id, mix.firstOrNull()?.id)
        assertEquals(25, mix.size)
        assertEquals(25, mix.map { it.id }.toSet().size)
        assertTrue(mix.all { it.genre == "Jazz" })
        assertTrue(mix.zipWithNext().all { (one, next) -> one.artist != next.artist }, "no artist twice in a row")
        assertEquals(mix.map { it.id }, similarSongs(seed, library, emptyMap(), day = 20_000).map { it.id })
        assertNotEquals(mix.map { it.id }, similarSongs(seed, library, emptyMap(), day = 20_000, turn = 1).map { it.id })
        // A song with no genre goes with its artist's others and what they are filed under.
        library = library + song("bare", "J3", null)
        assertTrue(similarSongs(library.last(), library, emptyMap(), day = 1).size > 10)
        assertTrue(similarSongs(song("alone", "Nobody", "Polka"), library, emptyMap(), day = 1).isEmpty())
        // One artist's library still makes a mix.
        val one = (0 until 12).map { song("s$it", "Solo", "Folk") }
        assertEquals(12, similarSongs(one[0], one, emptyMap(), day = 1).size)
    }

    @Test fun testTheNewestEpisodesOfEveryShow() {
        val now = 1_790_000_000_000L
        fun episode(id: String, daysAgo: Double) = PodcastEpisode(id = id, title = id, published = now - (daysAgo * 86_400_000).toLong(), duration = null, audio = "https://a.org/$id.mp3", byteLength = 0)
        val a = PodcastRef(feed = "a", title = "A")
        val b = PodcastRef(feed = "b", title = "B")
        val shows = listOf(
            a to listOf(episode("a1", daysAgo = 1.0), episode("a2", daysAgo = 8.0), episode("a3", daysAgo = 90.0)),
            b to listOf(episode("b1", daysAgo = 0.5), episode("b2", daysAgo = 60.0), episode("b3", daysAgo = 70.0)),
        )
        val list = latestEpisodes(shows, now = now) { episode ->
            when (episode.id) {
                "a2" -> ListenState.Played to 1L
                "b2" -> ListenState.InProgress(left = 60.0) to 5L
                "a3" -> ListenState.InProgress(left = 60.0) to 9L
                "b3" -> ListenState.Unplayed to 0L
                else -> null
            }
        }
        assertEquals(listOf("a3", "b2", "b1", "a1", "b3"), list.map { it.episode.id })
        assertEquals(a, list.firstOrNull()?.show)
        assertTrue(latestEpisodes(emptyList(), now = now) { null }.isEmpty())

        val feed = listOf(episode("n1", daysAgo = 0.0), episode("n2", daysAgo = 1.0), episode("n3", daysAgo = 2.0), episode("n4", daysAgo = 3.0))
        assertEquals(listOf("n1", "n2"), episodesToFetch(feed, AutoDownload.newestThree, onPhone = setOf("n3"), letGo = emptySet()).map { it.id })
        assertEquals(listOf("n1"), episodesToFetch(feed, AutoDownload.newestThree, onPhone = emptySet(), letGo = emptySet()).map { it.id }, "a show nothing was fetched from starts with one")
        assertEquals(emptyList(), episodesToFetch(feed, AutoDownload.newest, onPhone = setOf("n4"), letGo = setOf("n1")))
        assertEquals(emptyList(), episodesToFetch(feed, AutoDownload.off, onPhone = emptySet(), letGo = emptySet()))
    }

    @Test fun testRewindingGrowsWithThePause() {
        assertEquals(listOf(0.0, 3.0, 10.0, 20.0, 30.0), listOf(5.0, 60.0, 1200.0, 7200.0, 200_000.0).map { smartRewind(after = it) })
    }

    @Test fun testAPlaceThatDidNotMoveKeepsItsTime() {
        val book = id("book")
        val left = bookmarkNoting(null, track = book, position = 40.0, duration = 0.0, atMillis = 1000)
        val again = bookmarkNoting(left, track = book, position = 40.2, duration = 600.0, atMillis = 9000)
        assertEquals(1000L, again.updatedAtMillis)
        assertEquals(600.0, again.duration)
        assertEquals(9000L, bookmarkNoting(left, track = book, position = 41.0, duration = 600.0, atMillis = 9000).updatedAtMillis)
        assertEquals(9000L, bookmarkNoting(left, track = id("next"), position = 40.0, duration = 600.0, atMillis = 9000).updatedAtMillis)
        var points = ResumePoints()
        points = points.note(book, position = 0.0, duration = 600.0, atMillis = 1000)
        points = points.note(book, position = 0.1, duration = 600.0, atMillis = 9000)
        assertEquals(1000L, points.points["book"]?.updatedMillis)
        points = points.note(book, position = 30.0, duration = 600.0, atMillis = 9000)
        assertEquals(9000L, points.points["book"]?.updatedMillis)
    }

    @Test fun testTheCopyThatStaysTakesOverPlaysAndStars() {
        val spare = id("x")
        val kept = id("y")
        var history: PlayHistory = mapOf("x" to PlayRecord(plays = 3, lastPlayedMillis = 50, rating = 4), "y" to PlayRecord(plays = 2, lastPlayedMillis = 90, rating = 1))
        history = handOver(history, from = spare, to = kept)
        assertEquals(mapOf("y" to PlayRecord(plays = 5, lastPlayedMillis = 90, rating = 4)), history)
        history = handOver(history, from = spare, to = kept)
        assertEquals(5, history["y"]?.plays)
    }

    @Test fun testAFolderHasItsPlaylistsToo() {
        val root = Fixture.makeRoot()
        try {
            assertTrue(File(root, "In").mkdirs())
            for (name in listOf("a.M3U", "In/b.m3u8", "c.mp3", "d.txt")) File(root, name).writeText("x")
            assertEquals(listOf("a.M3U", "b.m3u8"), playlistFiles(root).map { it.name }.sorted())
            assertEquals(listOf("c.mp3"), audioFiles(root).map { it.name })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testStorageIsListedLargestFirst() {
        fun file(id: String, album: String, bytes: Long, folder: String = "Music"): Track =
            sampleTrack(id = id, title = id, album = album).copy(byteLength = bytes, relativePath = "$folder/$album/$id.mp3")
        val tracks = listOf(file("s1", "Small", 10), file("b1", "Big", 500), file("b2", "Big", 600), file("e1", "Show", 5), file("k1", "Book", 7, folder = "Audiobooks"))
        val show: (Track) -> PodcastRef? = { if (it.id.rawValue == "e1") PodcastRef("https://a.org/f", "My Show") else null }
        assertEquals(listOf("Big", "Small"), storageShares(StoragePart.music, tracks, show).map { it.title })
        assertEquals(1100L, storageShares(StoragePart.music, tracks, show).firstOrNull()?.bytes)
        assertEquals(listOf("My Show"), storageShares(StoragePart.podcasts, tracks, show).map { it.title })
        assertEquals(listOf("k1"), storageShares(StoragePart.books, tracks, show).flatMap { it.tracks }.map { it.id.rawValue })
        assertEquals(listOf("0 KB", "1 KB", "999 KB", "12 MB", "1.2 GB", "128 GB"), listOf(0L, 400L, 999_000L, 12_400_000L, 1_240_000_000L, 128_000_000_000L).map(::sizeText))
        assertEquals("10.0 GB", sizeText(9_950_000_000L)) // Added: rounded as Foundation rounds it.
        // Two files of one song: the spare is the one the menus do not list.
        val twice = listOf(sampleTrack(id = "x", title = "Same"), sampleTrack(id = "y", title = "Same"), sampleTrack(id = "z", title = "Other"))
        assertEquals(1, spareCopies(twice) { 0.0 }.size)
        assertNotNull(SongCopies(twice).listedAs[spareCopies(twice) { 0.0 }[0].id])
        val lists = UserPlaylists(onTheGo = listOf("y", "z"), lists = listOf(UserPlaylist(id = "p", name = "P", items = listOf("z", "y", "y")))).replace(SongCopies(twice).listedAs)
        assertEquals(listOf("x", "z"), lists.onTheGo)
        assertEquals(listOf("z", "x", "x"), lists.lists[0].items)
    }

    @Test fun testTwoShowsOfOneNameAreTwoRowsInStorage() {
        val tracks = listOf(sampleTrack(id = "a1"), sampleTrack(id = "b1"), sampleTrack(id = "a2"))
        val shares = storageShares(StoragePart.podcasts, tracks) { PodcastRef("https://${it.id.rawValue.take(1)}.org/f", "News") }
        assertEquals(listOf("News", "News"), shares.map { it.title })
        assertEquals(listOf(listOf("a1", "a2"), listOf("b1")), shares.map { share -> share.tracks.map { it.id.rawValue } })
    }

    /**
     * A live take can have the names of the song, and files without tags all share theirs, "Track 01"
     * of an unknown album. Only a copy that plays as long as the one listed can go.
     */
    @Test fun testRecordingsThatOnlyShareTheirNamesAreNotSpare() {
        fun file(id: String, bytes: Long, by: String = "Ada", format: AudioFormat = AudioFormat.mp3): Track =
            sampleTrack(id = id, title = "Track 01", album = "One", artist = by).copy(byteLength = bytes, format = format)
        val lengths = mapOf("flac" to 200.1, "mp3" to 201.0, "live" to 251.0)
        fun spares(vararg tracks: Track) = spareCopies(tracks.toList()) { lengths[it.id.rawValue] ?: 0.0 }.map { it.id.rawValue }
        assertEquals(listOf("mp3"), spares(file("mp3", 4000), file("live", 5000), file("flac", 30_000, format = AudioFormat.flac)))
        assertEquals(emptyList(), spares(file("mp3", 4000), file("other", 5000)), "its length is not known")
        assertEquals(listOf("b"), spares(file("a", 4000), file("b", 4000)))
        assertEquals(emptyList(), spares(file("mp3", 4000, by = "Unknown artist"), file("flac", 30_000, by = "Unknown artist", format = AudioFormat.flac)))
    }
}
