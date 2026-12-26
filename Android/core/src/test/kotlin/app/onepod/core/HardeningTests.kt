package app.onepod.core

import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/HardeningTests.swift.

/** Things that went wrong with real files, feeds, servers and full phones, each kept from coming back. */
class HardeningTests {
    // MARK: Heard to the end

    @Test fun testNotingThePlaceOfAFinishedEpisodeAtItsEndLeavesItPlayed() {
        val id = id("ep")
        var points = ResumePoints()
        points = points.note(id, position = 3500.0, duration = 3600.0, atMillis = 1)
        points = points.finished(id, atMillis = 2)
        // The last episode of a list stays loaded at its end. Leaving the app notes the place again.
        points = points.note(id, position = 3600.0, duration = 3600.0, atMillis = 3)
        assertEquals(ListenState.Played, points.state(id))
        points = points.note(id, position = 3590.0, duration = 3600.0, atMillis = 4)
        assertEquals(ListenState.Played, points.state(id))
        points = points.note(id, position = 60.0, duration = 3600.0, atMillis = 5)
        assertEquals(ListenState.InProgress(left = 3540.0), points.state(id), "heard again from near its start")
    }

    @Test fun testAFinishedBookStaysFinishedWhileItSitsAtItsEnd() {
        val last = id("p2")
        val first = id("p1")
        val done = AudiobookBookmark.of(first, position = 0.0, duration = 0.0, updatedAtMillis = 5, finished = true)
        assertEquals(done, bookmarkNoting(done, track = last, position = 600.0, duration = 600.0, atMillis = 9))
        val again = bookmarkNoting(done, track = first, position = 40.0, duration = 600.0, atMillis = 10)
        assertFalse(again.finished)
        assertEquals(40.0, again.position)
        assertFalse(bookmarkNoting(null, track = last, position = 600.0, duration = 600.0, atMillis = 9).finished)
    }

    @Test fun testABookLeftAtTheEdgeOfAPartIsStillStarted() {
        val parts = (1..20).map { sampleTrack(id = "p$it", title = "Part $it", number = it) }
        val book = Audiobook(key = BookKey(author = "A", title = "B"), title = "B", author = "A", tracks = parts)
        fun mark(part: Int, position: Double) = AudiobookBookmark.of(parts[part - 1].id, position, duration = 600.0, updatedAtMillis = 1)
        // A second into part seven: the book goes on there.
        assertEquals(BookPlace(part = 6, position = 1.0), resumePlace(book, mark(7, 1.0)))
        assertEquals("Part 7/20", audiobookRowHint(book, mark(7, 1.0)))
        // Three seconds before the end of part six: part seven is next.
        assertEquals(BookPlace(part = 6, position = 0.0), resumePlace(book, mark(6, 597.0)))
        assertEquals("Part 7/20", audiobookRowHint(book, mark(6, 597.0)))
        assertEquals(BookPlace(part = 5, position = 300.0), resumePlace(book, mark(6, 300.0)))
        // Not begun, at the very end, finished, or a part that is gone.
        assertNull(resumePlace(book, mark(1, 1.0)))
        assertNull(resumePlace(book, mark(20, 598.0)))
        assertNull(resumePlace(book, null))
        assertNull(resumePlace(book, AudiobookBookmark.of(parts[6].id, position = 90.0, duration = 600.0, updatedAtMillis = 1, finished = true)))
        assertNull(resumePlace(book, AudiobookBookmark.of(id("gone"), position = 90.0, duration = 600.0, updatedAtMillis = 1)))
        val single = Audiobook(key = book.key, title = "B", author = "A", tracks = listOf(parts[0]))
        assertNull(resumePlace(single, mark(1, 597.0)))
        assertEquals(BookPlace(part = 0, position = 300.0), resumePlace(single, mark(1, 300.0)))
    }

    // MARK: Lists with a missing file

    private fun playing(tracks: List<Track>, at: Int): Pair<PlaybackController, ManualEngine> {
        val engine = ManualEngine()
        val controller = PlaybackController(engine)
        controller.play(tracks[at], file(tracks[at])!!, CollectionKind.owned, at)
        return controller to engine
    }

    private fun file(track: Track): String? = if (track.available) "file:///music/${track.id.rawValue}.mp3" else null

    @Test fun testASongWhoseFileIsGoneIsPassedOver() {
        val list = (1..4).map { sampleTrack(id = "s$it", title = "Song $it", number = it).copy(available = it != 2) }
        val (controller, engine) = playing(list, at = 0)
        controller.advanceAfterEnd(list, ::file)
        assertEquals("s3", controller.track?.id?.rawValue, "the list goes on past the missing song")
        assertTrue(engine.isPlaying)
        assertEquals(2, controller.listIndex)
        engine.position = 1.0
        controller.skip(-1, list, ::file)
        assertEquals("s1", controller.track?.id?.rawValue)
        controller.skip(1, list, ::file)
        assertEquals("s3", controller.track?.id?.rawValue)
    }

    @Test fun testAListWhoseRestIsGoneStopsAndRepeatAllComesRound() {
        val list = (1..3).map { sampleTrack(id = "s$it", title = "Song $it", number = it).copy(available = it == 1) }
        val (controller, engine) = playing(list, at = 0)
        engine.position = 30.0
        controller.advanceAfterEnd(list, ::file)
        assertFalse(engine.isPlaying)
        assertEquals("s1", controller.track?.id?.rawValue)
        engine.play()
        controller.advanceAfterEnd(list, ::file, RepeatMode.all)
        assertTrue(engine.isPlaying, "repeat all plays the one song there is, again")
        assertEquals(0.0, engine.position)
    }

    @Test fun testNextInAListOfOneSongStartsItAgain() {
        val list = listOf(sampleTrack(id = "only"))
        val (controller, engine) = playing(list, at = 0)
        engine.position = 20.0
        controller.skip(1, list, ::file)
        assertEquals(0.0, engine.position)
        assertTrue(engine.isPlaying)
        engine.position = 20.0
        controller.pause()
        controller.skip(1, list, ::file)
        assertEquals(0.0, engine.position)
        assertFalse(engine.isPlaying, "paused, it stays paused")
    }

    @Test fun testAFileThatCannotBeOpenedIsPassedOver() {
        /** Opens every file but one, as an audio player meeting a damaged file does. */
        class Picky : PlaybackEngine {
            var bad: String? = null
            override var isPlaying = false
            override var position = 0.0
            override var duration = 100.0
            override var loadedURL: String? = null
            override fun load(url: String) {
                if (url == bad) throw IOException("The file is damaged.")
                loadedURL = url
                position = 0.0
            }
            override fun play() { isPlaying = true }
            override fun pause() { isPlaying = false }
            override fun seek(to: Double) { position = to }
        }
        val tracks = (1..3).map { sampleTrack(id = "p$it", number = it) }
        val engine = Picky()
        engine.bad = file(tracks[1])
        val controller = PlaybackController(engine)
        controller.play(tracks[0], file(tracks[0])!!, CollectionKind.owned, 0)
        controller.skip(1, tracks, ::file)
        assertEquals(tracks[2].id, controller.track?.id)
        controller.skip(-1, tracks, ::file)
        assertEquals(tracks[0].id, controller.track?.id)
        controller.advanceAfterEnd(tracks, ::file)
        assertEquals(tracks[2].id, controller.track?.id)
        // With nothing else in the list, the reason is told.
        engine.bad = file(tracks[0])
        engine.loadedURL = null
        assertFailsWith<IOException> { controller.skip(1, listOf(tracks[0]), ::file) }
    }

    // MARK: A full phone, and files that went missing

    /** The Swift's errors are Foundation's. These are the ways the JVM and Android say it. */
    @Test fun testAFullPhoneIsCalledFullHoweverTheSystemSaysIt() {
        val system = IOException("write failed: ENOSPC (No space left on device)")
        assertEquals(ImportFailureReason.noSpace, importFailure(system))
        assertEquals(ImportFailureReason.noSpace, importFailure(IOException("No space left on device")))
        assertEquals(ImportFailureReason.noSpace, importFailure(IOException("The song could not be copied.", system)))
        assertEquals(ImportFailureReason.unreadable, importFailure(FileNotFoundException("song.mp3 (No such file or directory)")))
    }

    @Test fun testACopyThatFailsLeavesNothingBehind() {
        val root = Fixture.makeRoot()
        try {
            // A folder cannot be read as a file.
            val folder = File(root, "album.mp3")
            check(folder.mkdirs())
            val scratch = File(root, "scratch")
            assertFails { stageCopy(of = folder, into = scratch) }
            assertContentEquals(emptyArray<String>(), scratch.list())
            // The JVM refuses a folder before the copy is begun, so this one fails half way, as on a
            // full disk: it writes to a pipe, and whoever reads the pipe hangs up after one byte.
            val song = File(root, "song.mp3").apply { writeBytes(ByteArray(1024 * 1024)) }
            val pipe = File(root, "copy.partial")
            check(ProcessBuilder("mkfifo", pipe.path).start().waitFor() == 0)
            val reader = thread { FileInputStream(pipe).use { it.read() } }
            assertFailsWith<IOException> { streamCopy(from = song, to = pipe) }
            reader.join()
            assertFalse(pipe.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testASongWhoseFileIsGoneCanBeAddedAgainAndKeepsItsPlaceInPlaylists() {
        val root = Fixture.makeRoot()
        try {
            val store = LibraryStore(root)
            val file = File(Fixture.audio, "glass.mp3")
            val source = ImportSource(relativePath = "Album/glass.mp3", modifiedAtMillis = 5, file = file)
            val id = store.import(listOf(source)).added.first()
            val size = store.ownedTracks().first().byteLength
            assertEquals(id, store.imported("Album/glass.mp3", byteLength = size, modifiedAtMillis = 5))
            check(store.fileURL(id).delete())
            assertEquals(listOf(false), store.ownedTracks().map { it.available })
            assertNull(store.imported("Album/glass.mp3", byteLength = size, modifiedAtMillis = 5), "it has to be copied again")
            assertEquals(listOf(id), store.import(listOf(source)).added, "the same song, under the id playlists know it by")
            assertEquals(listOf(true), store.ownedTracks().map { it.available })
            assertContentEquals(file.readBytes(), store.fileURL(id).readBytes())
            assertEquals(listOf(id), store.import(listOf(source)).duplicates)
            store.close()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testCoversPushedOutByNewerOnesAreNotReadAgainAtEveryLaunch() {
        val root = Fixture.makeRoot()
        try {
            var minted = 0
            val store = LibraryStore(
                root = root, files = POSIXFileStaging(root),
                mintID = { minted += 1; id("t$minted") },
                artworkBudget = ArtworkBudget(totalBytes = 3000),
            )
            fun cover(byte: Int): EmbeddedArtwork =
                assertNotNull(EmbeddedArtwork.of("image/jpeg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(996) { byte.toByte() }))
            for (number in 1..4) {
                val file = File(root, "s$number.mp3")
                file.writeBytes(ByteArray(100 + number) { number.toByte() })
                store.import(listOf(ImportSource(relativePath = "A/s$number.mp3", modifiedAtMillis = 1, file = file, tags = AudioTags(title = "s$number", artwork = cover(number)))))
            }
            assertEquals(3, store.tracksWithArtwork().size)
            assertEquals(emptyList(), store.artworkBacklog().map { it.id.rawValue })
            assertNull(store.artwork(id("t1")))
            // Given again, it is kept again.
            assertTrue(store.storeArtwork(cover(9), id("t1"), addedAtMillis = 1))
            assertNotNull(store.artwork(id("t1")))
            store.close()
        } finally {
            root.deleteRecursively()
        }
    }

    // MARK: Feeds as they are found

    private fun feed(channel: String, prefix: String = "<?xml version=\"1.0\"?>"): PodcastFeed =
        parsePodcastFeed("$prefix<rss><channel><title>Show</title>$channel</channel></rss>".toByteArray(Charsets.UTF_8))

    private fun item(title: String, date: String = "", extra: String = ""): String =
        "<item><title>$title</title><guid>$title</guid><pubDate>$date</pubDate>$extra<enclosure url=\"https://a.example/${abs(title.hashCode())}.mp3\" type=\"audio/mpeg\"/></item>"

    @Test fun testOneMistakeInAFeedDoesNotCutItOff() {
        assertEquals(listOf("A"), feed(item("A"), prefix = "\n<?xml version=\"1.0\"?>").episodes.map { it.title })
        assertEquals(listOf("A"), feed("<description>Q & A</description>" + item("A")).episodes.map { it.title })
        assertEquals(listOf("A", "B", "C"), feed(item("A") + item("B", extra = "<description>a&nbsp;b &c; \u000Bd</description>") + item("C")).episodes.map { it.title })
        // What stands in CDATA is not touched, and an address keeps its ampersands.
        val odd = feed("<description>R&B</description><item><title><![CDATA[Q & A]]></title><enclosure url=\"https://a.example/a.mp3?x=1&amp;y=2\" type=\"audio/mpeg\"/></item>")
        assertEquals(listOf("Q & A"), odd.episodes.map { it.title })
        assertEquals("https://a.example/a.mp3?x=1&y=2", odd.episodes.firstOrNull()?.audio)
        assertEquals(emptyList(), parsePodcastFeed("not a feed".toByteArray(Charsets.UTF_8)).episodes)
        assertEquals(emptyList(), parsePodcastFeed(ByteArray(0)).episodes)
    }

    @Test fun testTitlesDoNotShowTheirCodes() {
        assertEquals(
            listOf("Don\u2019t", "Tom & Jerry", "AT&T \u2014 café"),
            feed(item("<![CDATA[Don&#8217;t]]>") + item("Tom &amp;amp; Jerry") + item("AT&amp;T &amp;#x2014; caf&amp;eacute;")).episodes.map { it.title },
        )
        assertEquals("a &bogus; b & c &#0; &#99999999;", decodedEntities("a &bogus; b & c &#0; &#99999999;"))
    }

    @Test fun testDatesAsFeedsWriteThem() {
        assertEquals(1_767_600_000_000, podcastDate("Mon, 05 Jan 2026 08:00:00 GMT"))
        for (same in listOf(
            "Mon, 05 Jan 2026 08:00 GMT", "Mon, 05 Jan 26 08:00:00 GMT", "5 Jan 2026 08:00:00 +0000", "Mon, 5 January 2026 09:00:00 CET",
            "Mon, 05 Jan 2026 03:00:00 EST", "Thurs, 05 Jan 2026 08:00:00 UT", "2026-01-05T08:00:00Z", "2026-01-05T09:00:00+01:00", "2026-01-05T08:00:00.250Z",
            "Mon, 05 Jan 2026 13:30:00 +0530", "  Mon,05  Jan 2026 08:00:00 Z ", "Mon, 05 Jan 2026 08:00:00",
        )) {
            assertEquals(1_767_600_000.0, podcastDate(same)?.let { floor(it / 1000.0) }, same)
        }
        assertEquals(1_767_571_200_000, podcastDate("2026-01-05"))
        assertEquals(1_835_395_200_000, podcastDate("Tue, 29 Feb 2028 00:00:00 GMT"))
        for (bad in listOf("", "yesterday", "Mon, 32 Jan 2026 08:00:00 GMT", "Mon, 05 Foo 2026 08:00:00 GMT", "Mon, 05 Jan 2026 25:00:00 GMT", "2026-13-05T08:00:00Z")) {
            assertNull(podcastDate(bad), bad)
        }
    }

    @Test fun testTheNewestEpisodeComesFirstAndUndatedOnesKeepTheirPlace() {
        assertEquals(listOf("New", "Old"), feed(item("Old", date = "Mon, 05 Jan 2026 08:00 GMT") + item("New", date = "Mon, 12 Jan 2026 08:00 GMT")).episodes.map { it.title })
        assertEquals(
            listOf("C", "?", "B", "A"),
            feed(item("C", date = "Mon, 19 Jan 2026 08:00 GMT") + item("?") + item("B", date = "Mon, 12 Jan 2026 08:00 GMT") + item("A", date = "Mon, 05 Jan 2026 08:00 GMT")).episodes.map { it.title },
        )
        assertEquals(listOf("one", "two", "three"), feed(item("one") + item("two") + item("three")).episodes.map { it.title })
    }

    @Test fun testADurationIsANumberOfSecondsAnEpisodeCouldHave() {
        for (bad in listOf("inf", "nan", "1e400", "0x10", "-5", "", "1:2:3:4", "99999999999999999999", "::")) assertNull(podcastDuration(bad), bad)
        assertEquals(3723.0, podcastDuration("1:02:03"))
        assertEquals(90.5, podcastDuration("90.5"))
    }

    @Test fun testAddressesKeepTheirMeaning() {
        assertEquals(true, podcastSearchURL("C++")?.endsWith("term=C%2B%2B"))
        assertEquals("https://feeds.example.org/rss", secureURL("http://feeds.example.org:80/rss"))
        assertEquals("https://feeds.example.org:8080/rss", secureURL("http://feeds.example.org:8080/rss"))
    }

    @Test fun testDownloadedEpisodesStayListedWhenTheFeedDropsThem() {
        fun episode(id: String, day: Long?) =
            PodcastEpisode(id = id, title = id, published = day?.let { it * 86_400_000 }, duration = null, audio = "https://a.example/$id.mp3", byteLength = null)
        val before = listOf(episode("e", 5), episode("d", 4), episode("c", 3), episode("b", 2), episode("a", null))
        val fresh = listOf(episode("f", 6), episode("e", 5), episode("c", 3))
        assertEquals(listOf("f", "e", "d", "c", "b", "a"), episodesKeepingDownloads(fresh, before = before, downloaded = setOf("a", "b", "d", "e")).map { it.id })
        assertEquals(listOf("f", "e", "c"), episodesKeepingDownloads(fresh, before = before, downloaded = emptySet()).map { it.id })
        assertEquals(listOf("b"), episodesKeepingDownloads(emptyList(), before = before, downloaded = setOf("b")).map { it.id })
    }

    // MARK: Servers

    @Test fun testAnAddressPastedFromTheBrowserFindsTheServer() {
        for (pasted in listOf("https://c.example/login/", "https://c.example/index.php/", "https://c.example/remote.php/dav/files/mira/", "https://c.example/apps/files/files?dir=/", "c.example/index.php/apps/dashboard/", "https://c.example/")) {
            assertEquals("https://c.example", cloudServerURL(pasted), pasted)
        }
        assertEquals("https://home.example/nextcloud", cloudServerURL("https://home.example/nextcloud/index.php/login"))
        for (pasted in listOf("https://m.example/rest/", "https://m.example/login/", "https://m.example/app/", "https://m.example/app/#/login", "m.example")) {
            assertEquals("https://m.example", musicServerURL(pasted), pasted)
        }
        assertEquals("https://home.example/music", musicServerURL("https://home.example/music/app/"))
    }

    @Test fun testANumberTooLargeForACountDoesNotStopTheApp() {
        val reply = """{"subsonic-response":{"status":"ok","album":{"id":"1","name":"x","song":[{"id":"1","title":"x","size":1e30,"duration":-1e40}]}}}"""
        val songs = assertIs<ServerResult.Success<List<ServerSong>>>(parseServerAlbum(reply.toByteArray(Charsets.UTF_8))).value
        assertEquals(listOf("x"), songs.map { it.title })
        // No count, rather than the largest there is: that would be a song of eight exabytes.
        assertEquals(listOf(0L), songs.map { it.byteLength })
    }

    // MARK: Lyrics, genres and settings

    @Test fun testLyricsSentAsTextShowOnlyTheirWords() {
        assertEquals(listOf("Words", "[Chorus]", "More"), plainLyricLines("[ar:Queen]\n[ti: Song]\n[offset:+500]\n[00:01.00] [00:20.00] Words\n[Chorus]\n[00:30.00]More"))
    }

    @Test fun testGenresPastTheFirstListAreNamed() {
        assertEquals("Indie", cleanGenre("(131)"))
        assertEquals("Dubstep", cleanGenre("189"))
        assertEquals("Dance Hall", cleanGenre("(125)"))
        assertEquals("Psybient", cleanGenre("191"))
        assertNull(cleanGenre("192"))
    }

    @Test fun testAChoiceThisVersionDoesNotKnowLosesOnlyItself() {
        val saved = """{"shell":"chrome","lcd":"green","haptics":"yes","shuffle":"songs","repeat":"all","lowered":true}"""
        val settings = storedJson.decodeFromString(PlayerSettings.serializer(), saved)
        assertEquals(ShellFinish.violet, settings.shell)
        assertEquals(LCDAccent.green, settings.lcd)
        assertTrue(settings.haptics)
        assertEquals(ShuffleMode.songs, settings.shuffle)
        assertEquals(RepeatMode.all, settings.repeatMode)
        assertTrue(settings.lowered)
    }

    // MARK: Not in HardeningTests.swift

    /** The Swift reads this too, with no test of its own. */
    @Test fun testAWavFileNamesItsGenre() {
        fun chunk(id: String, body: ByteArray): ByteArray =
            id.toByteArray() + byteArrayOf(body.size.toByte(), 0, 0, 0) + body
        val list = chunk("LIST", "INFO".toByteArray() + chunk("INAM", "Glass\u0000".toByteArray()) + chunk("IGNR", "Ambient\u0000".toByteArray()))
        val tags = readTags("RIFF".toByteArray() + byteArrayOf((list.size + 4).toByte(), 0, 0, 0) + "WAVE".toByteArray() + list)
        assertEquals("Glass", tags.title)
        assertEquals("Ambient", tags.genre)
    }

    /**
     * The JVM the tests run on has methods of java.io.InputStream that Android has only from
     * version 13, and the app runs from Android 10: the first import stopped it there.
     */
    @Test fun testAnImportCallsNothingOlderAndroidsLack() {
        val source = File("src/main/kotlin/app/onepod/core").walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        for (call in listOf("readNBytes", "readAllBytes", "skipNBytes", "transferTo")) {
            assertFalse(source.contains(".$call("), "Android 10 to 12 have no InputStream.$call")
        }
        // A file shorter than the header that is asked for is read to its end.
        val root = Fixture.makeRoot()
        try {
            val short = File(root, "short.mp3").apply { writeBytes("fLaC!".toByteArray()) }
            val store = LibraryStore(File(root, "library"))
            assertEquals(1, store.import(listOf(ImportSource(relativePath = "short.mp3", modifiedAtMillis = 1, file = short))).added.size)
            assertEquals(listOf(AudioFormat.flac), store.ownedTracks().map { it.format })
            store.close()
        } finally {
            root.deleteRecursively()
        }
    }
}
