package app.onepod.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/AudiobookTests.swift.

class AudiobookTests {
    private fun mp4Box(type: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val size = 8 + body.size
        out.write(ByteBuffer.allocate(4).putInt(size).array())
        out.write(type.toByteArray(Charsets.UTF_8))
        out.write(body)
        return out.toByteArray()
    }

    private fun makeNeroChplMP4(version: Int, chapters: List<Pair<Double, String>>): ByteArray {
        val ftypBody = ByteArrayOutputStream()
        ftypBody.write("M4B ".toByteArray(Charsets.UTF_8))
        ftypBody.write(byteArrayOf(0, 0, 0, 0))
        ftypBody.write("M4B mp42isom".toByteArray(Charsets.UTF_8))
        val ftyp = mp4Box("ftyp", body = ftypBody.toByteArray())

        val chplBody = ByteArrayOutputStream()
        chplBody.write(byteArrayOf(version.toByte(), 0, 0, 0))
        if (version == 1) {
            chplBody.write(byteArrayOf(0, 0, 0, 0))
        }
        chplBody.write(chapters.size)
        for ((seconds, title) in chapters) {
            val ticks = (seconds * 10_000_000.0).roundToLong()
            chplBody.write(ByteBuffer.allocate(8).putLong(ticks).array())
            val titleBytes = title.toByteArray(Charsets.UTF_8)
            chplBody.write(titleBytes.size)
            chplBody.write(titleBytes)
        }
        val chpl = mp4Box("chpl", body = chplBody.toByteArray())
        val udta = mp4Box("udta", body = chpl)
        val moov = mp4Box("moov", body = udta)
        return ftyp + moov
    }

    @Test fun testM4BFormatSniffingByExtensionAndFtypBrand() {
        val m4bBytes = makeNeroChplMP4(version = 1, chapters = listOf(0.0 to "Intro"))
        assertEquals(AudioFormat.m4b, sniffFormat(header = ByteArray(0), filename = "book.m4b"))
        assertEquals(AudioFormat.m4b, sniffFormat(header = m4bBytes, filename = "book.M4B"))
        // Even if renamed to .m4a, an ISO-BMFF file with major brand "M4B " is recognised as .m4b.
        assertEquals(AudioFormat.m4b, sniffFormat(header = m4bBytes, filename = "book.m4a"))
        assertEquals("M4B", AudioFormat.m4b.label)

        val m4aBody = "M4A ".toByteArray(Charsets.UTF_8) + byteArrayOf(0, 0, 0, 0)
        val m4aBytes = mp4Box("ftyp", body = m4aBody)
        assertEquals(AudioFormat.m4a, sniffFormat(header = m4aBytes, filename = "song.m4a"))
    }

    @Test fun testReadMP4NeroChaptersVersion0AndVersion1AndFile() {
        val v1 = makeNeroChplMP4(
            version = 1,
            chapters = listOf(
                0.0 to "Prologue",
                125.5 to "Chapter 1 — The Sea",
                600.0 to "   ",
            ),
        )
        val parsedV1 = readMP4Chapters(data = v1)
        assertEquals(3, parsedV1.size)
        assertEquals(listOf("Prologue", "Chapter 1 — The Sea", "Chapter 3"), parsedV1.map { it.title })
        assertEquals(0.0, parsedV1[0].start, 0.001)
        assertEquals(125.5, parsedV1[0].duration, 0.001)
        assertEquals(125.5, parsedV1[1].start, 0.001)
        assertEquals(474.5, parsedV1[1].duration, 0.001)
        assertEquals(600.0, parsedV1[2].start, 0.001)

        // Version 0 box (no 4-byte reserved field before count).
        val v0 = makeNeroChplMP4(
            version = 0,
            chapters = listOf(
                30.0 to "Second",
                0.0 to "First",
            ),
        )
        val parsedV0 = readMP4Chapters(data = v0)
        assertEquals(listOf("First", "Second"), parsedV0.map { it.title }, "chapters sort by start time")
        assertEquals(30.0, parsedV0[0].duration, 0.001)

        // File-based reader matches in-memory parser.
        val dir = Fixture.makeRoot()
        val file = File(dir, "book.m4b")
        file.writeBytes(v1)
        assertEquals(parsedV1, readMP4Chapters(file = file))

        // Broken / truncated bytes return empty cleanly.
        assertTrue(readMP4Chapters(data = ByteArray(0)).isEmpty())
        assertTrue(readMP4Chapters(data = "not an mp4".toByteArray(Charsets.UTF_8)).isEmpty())
        assertTrue(readMP4Chapters(data = v1.copyOf(28)).isEmpty())
    }

    // Adapted: the iPhone's iTunes-library book (`itunes-book-`) is a phone-library book
    // (`phone-book-`) here, and its songs (`itunes-`) are `phone-` songs. The Apple Music cloud
    // book (`apple-book-`) has no Android counterpart, so that line is left out.
    @Test fun testAudiobookClassificationAndRelativePath() {
        val m4b = sampleTrack(id = "b1", title = "Dune").copy(format = AudioFormat.m4b)
        assertTrue(m4b.isAudiobook)

        val inFolder = sampleTrack(id = "b2", title = "Part 1", folder = "Audiobooks/Dune").copy(relativePath = "Audiobooks/Dune/01.mp3")
        assertTrue(inFolder.isAudiobook)

        val phoneBook = sampleTrack(id = "phone-book-a1", title = "Synced Book")
        assertTrue(phoneBook.isAudiobook)

        val song = sampleTrack(id = "s1", title = "Regular Song", folder = "Music/Album")
        assertFalse(song.isAudiobook)
        assertFalse(sampleTrack(id = "phone-a1", title = "Phone Song").isAudiobook)

        assertEquals("Audiobooks/Dune/01.mp3", audiobookRelativePath("Dune/01.mp3"))
        assertEquals("Audiobooks/Dune/01.mp3", audiobookRelativePath("/Dune/01.mp3"))
        assertEquals("Audiobooks/Dune/01.mp3", audiobookRelativePath("Audiobooks/Dune/01.mp3"))
        assertEquals("Audiobooks/Dune/01.mp3", audiobookRelativePath("audiobooks/Dune/01.mp3"))
    }

    @Test fun testGroupAudiobooksMultiPartAndSingleFile() {
        val part2 = sampleTrack(id = "p2", title = "Chapter 2", album = "Dune", artist = "Frank Herbert", folder = "Audiobooks/Dune")
            .copy(relativePath = "Audiobooks/Dune/02.mp3", trackNumber = 2)
        val part1 = sampleTrack(id = "p1", title = "Chapter 1", album = "Dune", artist = "Frank Herbert", folder = "Audiobooks/Dune")
            .copy(relativePath = "Audiobooks/Dune/01.mp3", trackNumber = 1)

        val standalone = sampleTrack(id = "m1", title = "Foundation", album = "Unknown album", artist = "Isaac Asimov", folder = "Audiobooks")
            .copy(format = AudioFormat.m4b, relativePath = "Audiobooks/Foundation.m4b")

        val unavailable = sampleTrack(id = "gone", title = "Lost", album = "Lost", artist = "Author")
            .copy(format = AudioFormat.m4b, available = false)

        val books = groupAudiobooks(listOf(part2, standalone, part1, unavailable))
        assertEquals(listOf("Dune", "Foundation"), books.map { it.title })
        assertEquals(listOf(part1.id, part2.id), books[0].tracks.map { it.id })
        assertEquals(listOf(standalone.id), books[1].tracks.map { it.id })
        assertEquals(books[0].key, audiobookKey(part1))
        assertEquals(books[1].key, audiobookKey(standalone))
    }

    @Test fun testChapterNavigationBookmarksSpeedAndClockFormatting() {
        val chapters = listOf(
            AudioChapter.of(title = "Intro", start = 0.0, duration = 60.0),
            AudioChapter.of(title = "Ch 1", start = 60.0, duration = 120.0),
            AudioChapter.of(title = "Ch 2", start = 180.0, duration = 200.0),
        )
        assertEquals(0, chapterIndex(0.0, chapters))
        assertEquals(0, chapterIndex(59.9, chapters))
        assertEquals(1, chapterIndex(60.0, chapters))
        assertEquals(2, chapterIndex(250.0, chapters))
        assertNull(chapterIndex(10.0, emptyList()))

        // Forward skips to next chapter; nil at the final chapter.
        assertEquals(60.0, chapterSkipTarget(10.0, delta = 1, chapters = chapters))
        assertEquals(180.0, chapterSkipTarget(90.0, delta = 1, chapters = chapters))
        assertNull(chapterSkipTarget(200.0, delta = 1, chapters = chapters))

        // Backward restarts current chapter after 3s, or goes to previous chapter within 3s.
        assertEquals(60.0, chapterSkipTarget(70.0, delta = -1, chapters = chapters))
        assertEquals(0.0, chapterSkipTarget(62.0, delta = -1, chapters = chapters))
        assertEquals(0.0, chapterSkipTarget(10.0, delta = -1, chapters = chapters))
        assertEquals(0.0, chapterSkipTarget(1.0, delta = -1, chapters = chapters))

        // Bookmark resumability rules (3s start threshold, 5s end threshold).
        val id = id("b1")
        assertFalse(AudiobookBookmark.of(trackID = id, position = 2.0, duration = 600.0, updatedAtMillis = 0).isResumable)
        assertTrue(AudiobookBookmark.of(trackID = id, position = 45.0, duration = 600.0, updatedAtMillis = 0).isResumable)
        assertFalse(AudiobookBookmark.of(trackID = id, position = 596.0, duration = 600.0, updatedAtMillis = 0).isResumable)
        assertTrue(AudiobookBookmark.of(trackID = id, position = 45.0, duration = 0.0, updatedAtMillis = 0).isResumable)

        val bookTrack = sampleTrack(id = "b1", title = "Book").copy(format = AudioFormat.m4b)
        val book = Audiobook(key = audiobookKey(bookTrack), title = "Book", author = "Artist", tracks = listOf(bookTrack))
        assertEquals("M4B", audiobookRowHint(book, bookmark = null))
        assertEquals(
            "21%",
            audiobookRowHint(book, bookmark = AudiobookBookmark.of(trackID = id, position = 125.0, duration = 600.0, updatedAtMillis = 0)),
        )
        assertEquals(
            "1:01:05",
            audiobookRowHint(book, bookmark = AudiobookBookmark.of(trackID = id, position = 3665.0, duration = 0.0, updatedAtMillis = 0)),
        )
        val twoPartBook = Audiobook(key = audiobookKey(bookTrack), title = "Book", author = "Artist", tracks = listOf(bookTrack, sampleTrack(id = "b2", title = "Part 2")))
        assertEquals("2 parts", audiobookRowHint(twoPartBook, bookmark = null))
        assertEquals(
            "Part 1/2",
            audiobookRowHint(twoPartBook, bookmark = AudiobookBookmark.of(trackID = id, position = 45.0, duration = 600.0, updatedAtMillis = 0)),
        )

        // Speed cycling.
        var speed = AudiobookSpeed.x1_0
        val titles = mutableListOf<String>()
        for (ignored in AudiobookSpeed.entries) {
            titles.add(speed.title)
            speed = speed.next
        }
        assertEquals(listOf("1.0×", "1.25×", "1.5×", "1.75×", "2.0×"), titles)
        assertEquals(AudiobookSpeed.x1_0, speed)

        // H:MM:SS clock formatting.
        assertEquals("0:00", formatBookClock(0.0))
        assertEquals("0:00", formatBookClock(-5.0))
        assertEquals("0:00", formatBookClock(Double.NaN))
        assertEquals("1:05", formatBookClock(65.0))
        assertEquals("1:00:00", formatBookClock(3600.0))
        assertEquals("12:03:09", formatBookClock(43389.0))
    }

    @Test fun testBooksBeingReadComeFirstAndFinishedOnesLast() {
        fun book(name: String) = Audiobook(key = BookKey(author = "A", title = name), title = name, author = "A", tracks = listOf(sampleTrack(id = name + "1"), sampleTrack(id = name + "2")))
        val books = listOf("Ark", "Bay", "Cove", "Dune", "Eel").map(::book)
        fun mark(name: String, position: Double, at: Long, done: Boolean = false) =
            AudiobookBookmark.of(trackID = id(name + "1"), position = position, duration = 100.0, updatedAtMillis = at, finished = done)
        val marks = mapOf(
            books[0].key.storageKey to mark("Ark", 0.0, at = 9, done = true), books[1].key.storageKey to mark("Bay", 40.0, at = 5),
            books[3].key.storageKey to mark("Dune", 40.0, at = 8), books[4].key.storageKey to mark("Eel", 0.0, at = 9),
        )
        assertEquals(listOf("Dune", "Bay", "Cove", "Eel", "Ark"), booksByUse(books, marks).map { it.title })
        assertEquals(books.map { it.title }, booksByUse(books, emptyMap()).map { it.title })
    }

    @Test fun testMultiAlbumArtistAndMusicHierarchyNavigation() {
        val a1 = sampleTrack(id = "a1", title = "Track 1", album = "Bitches Brew", artist = "Miles Davis")
        val a2 = sampleTrack(id = "a2", title = "Track 2", album = "Kind of Blue", artist = "Miles Davis")
        val solo = sampleTrack(id = "b1", title = "Solo", album = "Only LP", artist = "One Album Artist")
        val tracks = listOf(a1, a2, solo)

        // Home -> Music -> Artists -> Miles Davis shows albums + All songs + About this artist.
        var state = NavigationState(surface = Surface.player, page = Page.Home(index = 1), collection = CollectionKind.owned, selectedTrackID = a1.id)
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(Page.Music(index = 0), state.page)

        // Music index 2 is Artists.
        state = reduce(state, NavCommand.Wheel(2), tracks).state
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(Page.Artists(index = 0), state.page)

        // Select Miles Davis (index 0 alphabetically).
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(Page.Artist("Miles Davis", index = 0), state.page)
        val milesRows = menuRows(page = state.page, tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings())
        assertEquals(listOf("Bitches Brew", "Kind of Blue", "All songs", "About this artist"), milesRows.map { it.title })

        // Opening All songs drills into Page.artistSongs with all tracks by Miles Davis.
        state = reduce(state, NavCommand.Wheel(2), tracks).state
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(Page.ArtistSongs("Miles Davis", index = 0), state.page)
        val allSongRows = menuRows(page = state.page, tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings())
        assertEquals(listOf("Track 1", "Track 2"), allSongRows.map { it.title })
        assertEquals(Page.Artist("Miles Davis", index = 2), reduce(state, NavCommand.Menu, tracks).state.page)

        // Single-album artist lists songs directly (no redundant album layer).
        val soloRows = menuRows(page = Page.Artist("One Album Artist", index = 0), tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings())
        assertEquals(listOf("Solo", "About this artist"), soloRows.map { it.title })

        // Home -> Audiobooks opens Page.audiobooks and MENU returns cleanly.
        var bookState = NavigationState(surface = Surface.player, page = Page.Home(index = 2), collection = CollectionKind.owned, selectedTrackID = a1.id)
        bookState = reduce(bookState, NavCommand.Select, tracks).state
        assertEquals(Page.Audiobooks(index = 0), bookState.page)
        assertEquals("Audiobooks", bookState.page.title)
        assertEquals(Page.Home(index = 2), reduce(bookState, NavCommand.Menu, tracks).state.page)
    }
}
