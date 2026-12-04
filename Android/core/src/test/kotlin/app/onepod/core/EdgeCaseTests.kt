package app.onepod.core

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/EdgeCaseTests.swift.

/**
 * Cases chosen to break things: random walks through the menus, hostile feeds and
 * server replies, odd names, empty libraries, and sensor garbage.
 */
class EdgeCaseTests {
    /** Swift's `Dice` struct, kept by one test at a time. Its wrapping `&*` and `&+` are plain Long arithmetic. */
    private class Dice(var seed: Long) {
        fun roll(sides: Int): Int {
            seed = seed * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            return ((seed ushr 33) % maxOf(1, sides).toLong()).toInt()
        }
    }

    private fun library(count: Int): List<Track> {
        val artists = listOf("", "Señor Ámbar", "Relay Desk", "Relay Desk", "A/B", "日本語")
        val albums = listOf("", "Low Tide", "Low Tide", "Signals", "…", "Low Tide")
        return (0 until count).map { index ->
            Track(
                id = id("t$index"), collection = CollectionKind.owned, relativePath = "Rips/$index.mp3", byteLength = 1,
                modifiedAtMillis = 0, title = if (index % 5 == 0) "" else "Song $index", artist = artists[index % artists.size],
                album = albums[index % albums.size], albumArtist = if (index % 4 == 0) "Various" else "", disc = 1, trackNumber = index,
                format = if (index % 3 == 0) AudioFormat.flac else AudioFormat.mp3, folder = if (index % 2 == 0) "Rips" else "", available = index % 7 != 6,
            )
        }
    }

    /** Two pages are the same screen when only the highlighted row differs. */
    private fun sameScreen(a: Page, b: Page): Boolean =
        a.replacingIndex(0) == b.replacingIndex(0)

    @Test fun testAnyRunOfCommandsLeavesTheMenusInAValidState() {
        // One broken step says enough. Thousands more of the same would bury it.
        // (Swift sets continueAfterFailure to false; a failed Kotlin assertion stops the test anyway.)
        for ((size, seed) in listOf(0 to 1L, 1 to 2L, 3 to 3L, 12 to 4L, 40 to 5L)) {
            val tracks = library(size)
            val dice = Dice(seed * 0x9E37_79B9L)
            var state = NavigationState.launch(demo = emptyList(), owned = tracks, savedCollection = CollectionKind.owned, checkpoint = null, settings = PlayerSettings())
            val known = tracks.map { it.id }.toSet()
            for (step in 0 until 4000) {
                val command: NavCommand = when (dice.roll(16)) {
                    0, 1, 2 -> NavCommand.Wheel(dice.roll(61) - 30)
                    3, 4, 5 -> NavCommand.Select
                    6, 7 -> NavCommand.Menu
                    8 -> NavCommand.PlayPause
                    9 -> NavCommand.Previous
                    10 -> NavCommand.Next
                    11 -> listOf(NavCommand.OpenImport, NavCommand.OpenSettings, NavCommand.ShowLibrary, NavCommand.ShowPlayer)[dice.roll(4)]
                    12 -> NavCommand.OpenAlbum(AlbumKey(artist = listOf("Relay Desk", "Nobody", "")[dice.roll(3)], title = listOf("Low Tide", "Gone", "")[dice.roll(3)]))
                    13 -> NavCommand.Play(id("t${dice.roll(size + 3)}"))
                    14 -> NavCommand.ImportFinished(added = dice.roll(3), loaded = null)
                    else -> NavCommand.ToggleCollection
                }
                // The collection toggles, so the tracks on screen do too. The demo collection is empty here.
                val onScreen = if (state.collection == CollectionKind.owned) tracks else emptyList()
                val result = reduce(state, command, onScreen)
                val after = result.state
                val context = "library $size, step $step, $command, page ${after.page}"
                val rows = menuRows(after.page, if (after.collection == CollectionKind.owned) tracks else emptyList(), after.collection, after.settings)

                assertTrue(after.page.index >= 0, context)
                if (rows.isNotEmpty()) {
                    assertTrue(after.page.index < rows.size, "the highlight is past the last row: $context")
                }
                val page = after.page
                if (page is Page.Shelf) {
                    assertTrue(page.index < maxOf(1, groupAlbums(if (after.collection == CollectionKind.owned) tracks else emptyList()).size), context)
                }
                val selected = after.selectedTrackID
                if (selected != null && after.collection == CollectionKind.owned) {
                    assertTrue(known.contains(selected), "a track that does not exist is selected: $context")
                }
                val transport = result.effect.transport
                if (transport is TransportRequest.Play) {
                    assertTrue(known.contains(transport.id), "asked to play a track that does not exist: $context")
                }
                val previous = after.backStack.lastOrNull()
                if (previous != null) {
                    assertFalse(sameScreen(previous, after.page), "the same screen was pushed on top of itself: $context")
                }
                assertTrue(after.backStack.size < 12, "the back stack keeps growing: $context")
                state = after
            }
        }
    }

    @Test fun testMenuAlwaysFindsItsWayHome() {
        val tracks = library(12)
        val dice = Dice(77)
        repeat(200) {
            var state = NavigationState.launch(demo = emptyList(), owned = tracks, savedCollection = CollectionKind.owned, checkpoint = null, settings = PlayerSettings())
            repeat(dice.roll(30)) {
                state = reduce(state, listOf(NavCommand.Select, NavCommand.Wheel(dice.roll(9) - 4), NavCommand.Next, NavCommand.OpenSettings, NavCommand.OpenImport)[dice.roll(5)], tracks).state
            }
            var presses = 0
            while (presses < 20) {
                if (state.page is Page.Home && state.backStack.isEmpty()) break
                state = reduce(state, NavCommand.Menu, tracks).state
                presses += 1
            }
            assertTrue(presses < 20, "MENU did not get back to the main menu from ${state.page}")
        }
    }

    @Test fun testHostileAndBrokenPodcastFeeds() {
        fun episodes(items: String): List<PodcastEpisode> =
            parsePodcastFeed("<rss><channel><title>T</title>$items</channel></rss>".toByteArray(Charsets.UTF_8)).episodes
        // Only web addresses are audio. A feed must not be able to point the downloader at a file on the phone.
        for (address in listOf("file:///etc/passwd", "ftp://example.org/a.mp3", "javascript:alert(1)", "data:audio/mpeg;base64,AAAA", "/relative/a.mp3", "")) {
            assertTrue(episodes("<item><title>x</title><enclosure url=\"$address\" type=\"audio/mpeg\"/></item>").isEmpty(), address)
        }
        assertEquals("Untitled episode", episodes("<item><enclosure url=\"https://a.example/x.mp3\" type=\"audio/mpeg\"/></item>").firstOrNull()?.title)
        assertEquals("https://a.example/x.mp3", episodes("<item><title>  </title><guid> </guid><enclosure url=\"https://a.example/x.mp3\"/></item>").firstOrNull()?.id)
        assertNull(episodes("<item><itunes:duration>-5</itunes:duration><enclosure url=\"https://a.example/x.mp3\"/></item>").firstOrNull()?.duration)
        assertNull(podcastDuration("1:2:3:4"))
        assertNull(podcastDuration(""))
        assertEquals(60.0, podcastDuration(" 01:00 "))
        // Cut off mid-document, and not a feed at all: whatever was whole is kept, nothing crashes.
        assertEquals(listOf("A"), parsePodcastFeed("<rss><channel><item><title>A</title><enclosure url=\"https://a.example/a.mp3\"/></item><item><title>B".toByteArray(Charsets.UTF_8)).episodes.map { it.title })
        assertTrue(parsePodcastFeed(ByteArray(0)).episodes.isEmpty())
        assertTrue(parsePodcastFeed(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x01)).episodes.isEmpty())
        assertEquals(0, parsePodcastFeed("<rss><channel><item><enclosure url=\"https://a.example/a.mp3\"/></item></channel></rss>".toByteArray(Charsets.UTF_8), limit = -3).episodes.size)

        for (junk in listOf("", "{", "[]", "{\"results\":5}", "{\"results\":[{\"feedUrl\":\"file:///x\"},{\"feedUrl\":\"notaurl\"},{\"feedUrl\":7}]}")) {
            assertTrue((runCatching { parsePodcastSearch(junk.toByteArray(Charsets.UTF_8)) }.getOrNull() ?: emptyList()).isEmpty(), junk)
        }

        for (title in listOf("../../etc/passwd", ".hidden", "a/b\\c:d*e?f\"g<h>i|j", "long ".repeat(80), "\u0000\u001F", "日本語のタイトル")) {
            val name = episodeFileName(title = title, audio = "https://a.example/a.MP3?token=1")
            assertFalse(name.contains("/"), name)
            assertFalse(name.contains("\\"), name)
            assertFalse(name.startsWith("."), name)
            assertTrue(name.endsWith(".mp3"), name)
            // Swift's `count` counts characters, not UTF-16 units.
            assertTrue(SwiftText.characters(name).size <= 90, name)
        }
    }

    @Test fun testNextcloudRepliesThatTryToLeaveTheFolder() {
        val account = CloudAccount(server = "https://example.org", user = "mira@example.org", appPassword = "p")
        fun listing(hrefs: List<String>): ByteArray =
            ("<d:multistatus xmlns:d=\"DAV:\">" + hrefs.joinToString("") { "<d:response><d:href>$it</d:href><d:propstat><d:prop><d:resourcetype/></d:prop></d:propstat></d:response>" } + "</d:multistatus>").toByteArray(Charsets.UTF_8)
        val base = "/remote.php/dav/files/mira%40example.org"
        val items = parseCloudListing(
            listing(
                listOf(
                    "$base/Music/ok.mp3",
                    "https://example.org$base/Music/absolute.flac",
                    "$base/Music/../../../etc/passwd.mp3",
                    "$base/Music/%2e%2e/%2e%2e/secret.mp3",
                    "$base/Music/./dot.mp3",
                    "$base/Other/elsewhere.mp3",
                    "$base/Music/deep/er.mp3",
                    "/somewhere/else/entirely.mp3",
                    "$base/Music/ok.mp3",
                    "$base/Music/",
                    "",
                ),
            ),
            account = account,
            path = "/Music/",
        )
        assertEquals(listOf("Music/absolute.flac", "Music/ok.mp3"), items.map { it.path })

        assertEquals("https://example.org/remote.php/dav/files/mira@example.org/a%20b/%C3%BC%3F.mp3", cloudFilesURL(account = account, path = "a b/ü?.mp3"))
        for (typed in listOf("http://x.example", "ftp://x.example", "https://", "://", "javascript:alert(1)", "\n")) {
            assertNull(cloudServerURL(typed), typed)
        }
        assertEquals("HTTPS://Cloud.Example.org:8443/nc", cloudServerURL("HTTPS://Cloud.Example.org:8443/nc/"))
        val server = "https://example.org"
        for (junk in listOf("", "{}", "{\"poll\":{}}", "{\"poll\":{\"token\":\"\",\"endpoint\":\"https://example.org/p\"},\"login\":\"https://example.org/l\"}", "{\"poll\":{\"token\":\"t\",\"endpoint\":\"http://example.org/p\"},\"login\":\"https://example.org/l\"}")) {
            assertNull(parseCloudLoginStart(junk.toByteArray(Charsets.UTF_8), server = server), junk)
        }
    }

    @Test fun testSearchAndPlaylistsOnOddLibraries() {
        assertTrue(SongIndex(emptyList()).search("anything").isEmpty())
        val index = SongIndex(library(40))
        for (query in listOf("", " ", "!!!", "…", "/", "song", "SONG 1", "日本語", "señor", "x".repeat(500), "a b c d e f g h", "\u0000")) {
            val found = index.search(query, limit = 7)
            assertTrue(found.size <= 7, query)
            assertTrue(found.all { it.available }, "an unavailable track was offered for $query")
            assertEquals(found.size, found.map { it.id }.toSet().size, "a track is listed twice for $query")
        }
        assertFalse(index.search("日本語").isEmpty())
        assertTrue(index.search("song", limit = 0).isEmpty())
        assertTrue(index.search("song", limit = -1).isEmpty())

        var history: PlayHistory = mapOf("ghost" to PlayRecord(plays = 9, lastPlayedMillis = 5, rating = 5))
        val tracks = library(40)
        history = recordPlay(history, track = tracks[1].id, atMillis = Long.MAX_VALUE)
        history = recordPlay(history, track = tracks[1].id, atMillis = -5)
        assertEquals(Long.MAX_VALUE, history[tracks[1].id.rawValue]?.lastPlayedMillis)
        for (kind in SmartPlaylist.entries) {
            for (limit in listOf(-1, 0, 1, 1000)) {
                val list = smartPlaylist(kind, tracks = tracks, history = history, day = 20_000, limit = limit)
                assertTrue(list.size <= maxOf(0, limit), "$kind limit $limit")
                assertTrue(list.all { it.available }, "$kind")
                assertEquals(list.size, list.map { it.id }.toSet().size, "$kind repeats a track")
            }
            assertTrue(smartPlaylist(kind, tracks = emptyList(), history = history, day = 1).isEmpty())
            assertTrue(smartPlaylist(kind, tracks = tracks.map { it.copy(available = false) }, history = history, day = 1).isEmpty())
        }
        // Swift's Int is 64 bits, as the day's Long is.
        for (day in listOf(Long.MIN_VALUE / 4, -1L, 0L, Long.MAX_VALUE / 4)) {
            assertFalse(smartPlaylist(SmartPlaylist.todaysMix, tracks = tracks, history = history, day = day).isEmpty(), "day $day")
        }
    }

    @Test fun testTiltSurvivesBadSensorReadings() {
        val filter = TiltFilter()
        filter.feed(gravityX = 0.0, gravityY = -1.0)
        for ((x, y) in listOf(Double.NaN to 0.0, 0.0 to Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY to Double.NaN, 1e308 to -1e308, 0.2 to -0.9)) {
            val tilt = filter.feed(gravityX = x, gravityY = y)
            assertTrue(tilt.x.isFinite() && tilt.y.isFinite(), "$x, $y gave $tilt")
            assertTrue(abs(tilt.x) <= 1)
            assertTrue(abs(tilt.y) <= 1)
        }
        // And it still works afterwards.
        var peak = 0.0
        repeat(60) { peak = maxOf(peak, abs(filter.feed(gravityX = 0.6, gravityY = -0.9).x)) }
        assertTrue(peak > 0.2)
        assertTrue(filter.x.isFinite())
    }

    @Test fun testWheelNeverInventsStepsOnARandomWalk() {
        val dice = Dice(99)
        repeat(50) {
            var angle = dice.roll(628).toDouble() / 100 - PI
            val gesture = WheelGesture(angle)
            var turned = 0.0
            var steps = 0
            repeat(400) {
                val delta = (dice.roll(41).toDouble() - 20) / 100
                turned += delta
                angle += delta
                while (angle > PI) angle -= 2 * PI
                while (angle < -PI) angle += 2 * PI
                steps += gesture.rotate(angle)
                assertTrue(abs(gesture.remainder) < WheelGesture.step + 1e-9)
            }
            assertEquals(turned, steps.toDouble() * WheelGesture.step + gesture.remainder, 1e-6, "steps and what is left over must add up to how far the wheel turned")
        }
        for (diameter in listOf(0.0, -10.0, 1.0, 44.0, 1e9)) {
            val session = WheelSession()
            session.send(WheelEvent.Down(WheelPoint(angle = 0.0, unitRadius = 0.4)), diameter)
            val effect = session.send(WheelEvent.Up(WheelPoint(angle = 0.0, unitRadius = 0.4)), diameter)
            assertEquals(0, effect.steps)
            assertNull(control(WheelPoint(angle = Double.NaN, unitRadius = Double.NaN), diameter)?.let { if (it == WheelControl.select) null else it })
        }
    }

    @Test fun testPlaybackAtTheEdgesOfAList() {
        val engine = ManualEngine()
        val controller = PlaybackController(engine)
        val file = fileAddress(File("/tmp/a.mp3"))
        // XCTAssertNoThrow: a throw fails the test.
        controller.skip(delta = 1, tracks = emptyList()) { file }
        controller.advanceAfterEnd(tracks = emptyList(), url = { file })
        assertNull(controller.track)
        controller.seekBy(-99.0)
        controller.pause()
        controller.toggle()
        assertFalse(engine.isPlaying, "nothing is loaded, so nothing should start")

        val one = sampleTrack(id = "one")
        controller.play(one, url = file, collection = CollectionKind.owned)
        controller.skip(delta = 1, tracks = listOf(one)) { file }
        assertEquals(one.id, controller.track?.id, "a list of one wraps onto itself")
        controller.skip(delta = -5, tracks = listOf(one)) { file }
        assertEquals(one.id, controller.track?.id)
        controller.skip(delta = 1, tracks = listOf(one)) { null }
        assertEquals(one.id, controller.track?.id, "a track with no file is not skipped to")
        controller.advanceAfterEnd(tracks = listOf(one), url = { file })
        assertFalse(engine.isPlaying, "the last track ends the list")

        val missing = sampleTrack(id = "missing").copy(available = false)
        controller.play(missing, url = file, collection = CollectionKind.owned)
        assertEquals(one.id, controller.track?.id, "a missing file does not replace what was loaded")
        assertFails { controller.play(sampleTrack(id = "web"), url = "https://example.org/a.mp3", collection = CollectionKind.owned) }

        engine.duration = Double.NaN
        controller.seekTo(1e12)
        assertTrue(engine.position.isFinite())
        engine.duration = 30.0
        controller.seekTo(-4.0)
        assertEquals(0.0, engine.position)
        controller.seekTo(999.0)
        assertEquals(30.0, engine.position)
    }

    @Test fun testImportKeepsEveryFileInsideTheLibrary() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val audio = File(Fixture.audio, "glass.mp3")
        val names = listOf("../../escape.mp3", "/abs/olute.mp3", "a/../../b.mp3", ".hidden.mp3", "日本語/曲.mp3", "n".repeat(300) + ".mp3", "trailing/slash/.mp3", "con\u0000trol.mp3")
        val report = store.import(names.mapIndexed { index, name -> ImportSource(relativePath = name, modifiedAtMillis = index.toLong(), file = audio) })
        assertEquals(names.size, report.added.size, "${report.failures}")
        for (added in report.added) {
            val stored = store.fileURL(added).toPath().normalize().toString()
            assertTrue(stored.startsWith(root.toPath().normalize().toString() + "/"), "$stored is outside the library")
        }
        val above = root.parentFile
        assertFalse(File(above, "escape.mp3").exists())
        assertFalse(File(above.parentFile, "escape.mp3").exists())

        // Nothing, a folder, and a file that vanishes are each reported, not thrown.
        assertTrue(store.import(emptyList()).results.isEmpty())
        val folder = store.import(listOf(ImportSource(relativePath = "dir.mp3", modifiedAtMillis = 1, file = root)))
        assertEquals(0, folder.added.size)
        val gone = store.import(listOf(ImportSource(relativePath = "gone.mp3", modifiedAtMillis = 1, file = File(root, "nope.mp3"))))
        assertEquals(listOf(ImportFailureReason.unreadable), gone.failures.map { it.reason })
        val empty = File(root, "empty.mp3")
        empty.writeBytes(ByteArray(0))
        assertEquals(0, store.import(listOf(ImportSource(relativePath = "empty.mp3", modifiedAtMillis = 1, file = empty))).added.size)
        assertEquals(names.size, store.ownedTracks().size)
        assertEquals(names.size, LibraryStore(root).ownedTracks().size, "the index reads back the same after reopening")
    }

    // MARK: - Episode names

    /**
     * A downloaded episode has no tags, so the reader calls it "Unknown artist". It is listed
     * under its show and the show's author instead.
     */
    @Test fun testEpisodesTakeTheirNamesFromTheShow() {
        val file = Track(
            id = id("e1"), collection = CollectionKind.owned, relativePath = "Podcasts/Waveform/waveform-ep-241.mp3", byteLength = 1,
            modifiedAtMillis = 0, title = "waveform-ep-241", artist = "Unknown artist", album = "Unknown album",
            albumArtist = "Unknown artist", disc = 1, trackNumber = 0, format = AudioFormat.mp3, folder = "Podcasts/Waveform", available = true,
        )
        val show = PodcastShow(feed = "https://example.com/feed", title = "Waveform", author = "Vox Media Podcast Network")

        val named = episodeTrack(file, title = "  The Folding Phone Episode ", show = show)
        assertEquals("The Folding Phone Episode", named.title)
        assertEquals("Vox Media Podcast Network", named.artist)
        assertEquals("Vox Media Podcast Network", named.albumArtist)
        assertEquals("Waveform", named.album)
        assertEquals(file.id, named.id)
        assertEquals(file.relativePath, named.relativePath)

        // No author in the directory or the feed: the show's own name is the artist.
        val anonymous = episodeTrack(file, title = null, show = PodcastShow(feed = "f", title = "Waveform", author = "  "))
        assertEquals("Waveform", anonymous.artist)
        assertEquals(file.title, anonymous.title, "with no feed title the file's own name stays")

        // Nothing known about the show: the track is left exactly as it was read.
        assertEquals(file, episodeTrack(file, title = "", show = null))
        assertEquals(file, episodeTrack(file, title = null, show = PodcastShow(feed = "f", title = "", author = "")))

        // A feed's author reaches the show, so a show opened by address is labelled too.
        val feed = parsePodcastFeed(
            """
            <rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
            <title>Waveform</title><itunes:author>Vox Media Podcast Network</itunes:author>
            <item><title>One</title><enclosure url="https://example.com/1.mp3" type="audio/mpeg"/></item>
            </channel></rss>
            """.trimIndent().toByteArray(Charsets.UTF_8),
        )
        assertEquals("Vox Media Podcast Network", feed.author)
        assertEquals("Vox Media Podcast Network", episodeTrack(file, title = feed.episodes.firstOrNull()?.title, show = PodcastShow(feed = "f", title = feed.title, author = feed.author)).artist)
    }
}

/** Swift's `URL(fileURLWithPath:)`, as the address the engine is given: `file:///…`. */
private fun fileAddress(file: File): String = file.toPath().toUri().toString()
