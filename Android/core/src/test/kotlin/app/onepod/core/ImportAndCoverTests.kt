package app.onepod.core

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/ImportAndCoverTests.swift.

class ImportAndCoverTests {
    // The iPhone always has ImageIO to shrink covers with. Here the tests install javax.imageio.
    @BeforeTest fun installPictures() = installImageIOPictures()

    @AfterTest fun removePictures() { Pictures.installed = null }

    // MARK: Large imports

    @Test fun testCopyingABigFileDoesNotHoldItInMemory() {
        val root = Fixture.makeRoot()
        try {
            val big = File(root, "big.flac")
            val megabytes = 96
            writeFile(big, megabytes = megabytes)
            val before = memoryFootprint()
            val copy = stageCopy(of = big, into = File(root, "scratch"))
            val grown = memoryFootprint() - before
            assertEquals((megabytes * 1024 * 1024).toLong(), copy.length())
            // The copy moves a megabyte at a time. Ten files of a hundred megabytes used to sit in
            // memory together, twice over, which is what stopped the app.
            assertTrue(grown < 24 * 1024 * 1024, "the copy kept ${grown / 1_048_576} MB alive")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testAStagedCopyIsTakenNotCopiedAgain() {
        val root = Fixture.makeRoot()
        try {
            val store = LibraryStore(File(root, "library"))
            val original = File(root, "picked.flac")
            val bytes = flac(title = "Moved", artist = "Mover", album = "Moving")
            original.writeBytes(bytes)
            val scratch = File(root, "scratch")
            val staged = stageCopy(of = original, into = scratch)
            val report = store.import(listOf(ImportSource(relativePath = "Moving/picked.flac", modifiedAtMillis = 5, file = staged, staged = true)))
            val id = assertNotNull(report.added.firstOrNull())
            assertFalse(staged.exists(), "the staged copy was moved into the library")
            assertTrue(original.exists(), "the listener's own file is untouched")
            assertContentEquals(bytes, store.fileURL(id).readBytes())
            // The tags were read before the file moved.
            assertEquals(listOf("Moved"), store.ownedTracks().map { it.title })
            assertEquals(listOf("Mover"), store.ownedTracks().map { it.artist })
            val incoming = File(root, "library/incoming")
            assertEquals(emptyList(), incoming.list()!!.toList())

            // The same file again is known before anything is copied.
            assertEquals(id, store.imported(relativePath = "Moving/picked.flac", byteLength = bytes.size.toLong(), modifiedAtMillis = 5))
            assertNull(store.imported(relativePath = "Moving/picked.flac", byteLength = bytes.size.toLong(), modifiedAtMillis = 6))
            assertNull(store.imported(relativePath = "Other/picked.flac", byteLength = bytes.size.toLong(), modifiedAtMillis = 5))
            // Handed in anyway, it is a duplicate, and the copy is left for whoever made it to remove.
            val again = stageCopy(of = original, into = scratch)
            val second = store.import(listOf(ImportSource(relativePath = "Moving/picked.flac", modifiedAtMillis = 5, file = again, staged = true)))
            assertEquals(listOf(id), second.duplicates)
            assertTrue(again.exists())
            assertEquals(1, store.ownedTracks().size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testAnImportEndingLeavesTheCopiesOfAnotherStillAtWork() {
        val root = Fixture.makeRoot()
        try {
            val original = File(root, "picked.flac")
            original.writeBytes(flac(title = "Shared"))
            val scratch = File(root, "scratch")
            // An album being kept from the music server, and a selection from the system picker, at the same time.
            val keeping = newScratchFolder(within = scratch)
            val adding = newScratchFolder(within = scratch)
            assertNotEquals(keeping, adding)
            assertEquals(scratch.canonicalFile, keeping.canonicalFile.parentFile)
            val kept = stageCopy(of = original, into = keeping)
            val added = stageCopy(of = original, into = adding)
            // The selection is in, and its scratch folder goes. The song being kept is still waiting for the library.
            adding.deleteRecursively()
            assertFalse(added.exists())
            assertTrue(kept.exists(), "another import's copy was removed under it")
            // At launch nothing is at work, and the whole scratch folder goes.
            scratch.deleteRecursively()
            assertFalse(kept.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testAnInterruptedStagedImportIsClearedOrFinishedOnReopen() {
        val root = Fixture.makeRoot()
        try {
            val library = File(root, "library")
            val bytes = flac(title = "Halfway")
            val original = File(root, "half.flac")
            original.writeBytes(bytes)
            fun staged(): ImportSource = ImportSource(
                relativePath = "half.flac", modifiedAtMillis = 1,
                file = stageCopy(of = original, into = File(root, "scratch")), staged = true,
            )
            val store = LibraryStore(library)
            assertFailsWith<Throwable> { store.importSources(listOf(staged()), crashAt = CrashPoint.afterPartial) }
            store.close()
            val cleared = LibraryStore(library)
            assertEquals(0, cleared.ownedTracks().size)
            assertEquals(emptyList(), File(library, "incoming").list()!!.toList())
            assertFailsWith<Throwable> { cleared.importSources(listOf(staged()), crashAt = CrashPoint.afterInsert) }
            cleared.close()
            val finished = LibraryStore(library)
            val tracks = finished.ownedTracks()
            assertEquals(listOf("Halfway"), tracks.map { it.title })
            assertContentEquals(bytes, finished.fileURL(assertNotNull(tracks.firstOrNull()).id).readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testTagsHandedInWithAFileAreTheOnesKept() {
        val root = Fixture.makeRoot()
        try {
            val store = LibraryStore(File(root, "library"))
            val file = File(root, "song.flac")
            file.writeBytes(flac(title = "In The File"))
            val picture = jpeg(side = 80)
            val given = AudioTags(title = "Handed In", artist = "Reader", album = "Folder Art", artwork = EmbeddedArtwork.of(mime = "image/jpeg", bytes = picture))
            val report = store.import(listOf(ImportSource(relativePath = "song.flac", modifiedAtMillis = 1, file = file, tags = given)))
            val id = assertNotNull(report.added.firstOrNull())
            assertEquals("Handed In", store.ownedTracks().firstOrNull()?.title)
            assertContentEquals(picture, store.artwork(id)?.bytes)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testAPickedFolderListsItsSongsAndFindsItsCover() {
        val root = Fixture.makeRoot()
        try {
            val folder = File(root, "Big Chair")
            val second = File(folder, "Disc 2")
            Files.createDirectories(second.toPath())
            val song = flac(title = "Shout")
            for (name in listOf("01.flac", "02.flac", "Disc 2/03.flac")) File(folder, name).writeBytes(song)
            File(folder, "notes.txt").writeBytes("words".toByteArray())
            File(folder, "Folder.JPG").writeBytes(jpeg(side = 16))
            File(folder, "back.jpg").writeBytes(jpeg(side = 16))

            val picked = assertNotNull(pickedFiles(at = folder))
            assertTrue(picked.isFolder)
            assertEquals(listOf("Big Chair/01.flac", "Big Chair/02.flac", "Big Chair/Disc 2/03.flac"), picked.files.map { it.relativePath })
            assertEquals(List(3) { song.size.toLong() }, picked.files.map { it.byteLength })
            assertTrue(picked.files.all { it.modifiedAtMillis > 0 })
            assertEquals("Folder.JPG", folderCover(folder)?.name)
            assertNull(folderCover(second), "a folder with no picture has no cover")

            val one = assertNotNull(pickedFiles(at = File(folder, "01.flac")))
            assertFalse(one.isFolder)
            assertEquals(listOf("01.flac"), one.files.map { it.relativePath })
            assertNull(pickedFiles(at = File(folder, "gone.flac")))

            // One picture under any name is the cover. Two with no telling name are not.
            File(second, "scan0001.png").writeBytes(jpeg(side = 16))
            assertEquals("scan0001.png", folderCover(second)?.name)
            File(second, "scan0002.png").writeBytes(jpeg(side = 16))
            assertNull(folderCover(second))
            assertNull(folderCover(File(folder, "nowhere")))

            // The cover is read as a picture, whatever its name claims.
            assertEquals("image/jpeg", folderArtwork(folder)?.mime)
            assertNull(folderArtwork(second))
            val fake = File(root, "Fake")
            Files.createDirectories(fake.toPath())
            File(fake, "cover.jpg").writeBytes("not a picture".toByteArray())
            assertNotNull(folderCover(fake))
            assertNull(folderArtwork(fake))
        } finally {
            root.deleteRecursively()
        }
    }

    // MARK: Covers

    @Test fun testEverySongKeepsItsCoverInALibraryOfOrdinarySize() {
        val root = Fixture.makeRoot()
        try {
            val store = LibraryStore(root)
            val cover = jpeg(side = 1400)
            assertTrue(cover.size > 150_000)
            val sources = mutableListOf<ImportSource>()
            for (index in 0 until 60) {
                val file = File(root, "in-$index.flac")
                file.writeBytes(flac(title = "Song $index", pictures = listOf(Triple(3, "image/jpeg", cover))))
                sources += ImportSource(relativePath = "Album/$index.flac", modifiedAtMillis = index.toLong(), file = file)
            }
            val report = store.import(sources)
            assertEquals(60, report.added.size)
            val kept = report.added.filter { store.artwork(it) != null }
            assertEquals(60, kept.size, "${60 - kept.size} songs lost their cover")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testACoverIsKnownByItsBytesNotItsLabel() {
        val picture = jpeg(side = 64)
        // "image/jpg" is not a registered type, and a great many taggers write it.
        val mislabeled = readTags(prefix = id3(title = "Fallin'", pictures = listOf(Triple(3, "image/jpg", picture))))
        assertEquals("Fallin'", mislabeled.title)
        assertEquals("image/jpeg", mislabeled.artwork?.mime)
        assertContentEquals(picture, mislabeled.artwork?.bytes)
        val unlabeled = readTags(prefix = id3(title = "Shout", pictures = listOf(Triple(3, "", picture))))
        assertContentEquals(picture, unlabeled.artwork?.bytes)
        // Something that is not a picture and does not claim to be one is still refused.
        assertNull(readTags(prefix = id3(title = "Text", pictures = listOf(Triple(3, "text/plain", "not a picture".toByteArray())))).artwork)
    }

    @Test fun testTheFrontCoverIsChosenOverOtherPictures() {
        val back = jpeg(side = 32)
        val front = jpeg(side = 48)
        assertNotEquals(back.toList(), front.toList())
        val disc = readTags(prefix = flac(title = "A", pictures = listOf(Triple(4, "image/jpeg", back), Triple(3, "image/jpeg", front), Triple(8, "image/jpeg", back))))
        assertContentEquals(front, disc.artwork?.bytes)
        assertContentEquals(front, readTags(prefix = id3(title = "A", pictures = listOf(Triple(0, "image/jpeg", back), Triple(3, "image/jpeg", front)))).artwork?.bytes)
        assertContentEquals(front, readTags(prefix = id3(title = "A", pictures = listOf(Triple(3, "image/jpeg", front), Triple(4, "image/jpeg", back)))).artwork?.bytes)
        // With no front cover, the first picture is the one.
        assertContentEquals(back, readTags(prefix = id3(title = "A", pictures = listOf(Triple(4, "image/jpeg", back), Triple(6, "image/jpeg", front)))).artwork?.bytes)
    }

    @Test fun testTagsAreReadHoweverFarIntoTheFileTheyReach() {
        val root = Fixture.makeRoot()
        try {
            // A five-megabyte cover written ahead of the names, as some taggers do.
            val cover = jpeg(side = 64) + ByteArray(5 * 1024 * 1024)
            val disc = flac(title = "Far In", artist = "Deep", pictures = listOf(Triple(3, "image/jpeg", cover)), picturesFirst = true, padding = 8192)
            assertNull(readTags(prefix = disc).title, "four megabytes of prefix stop short of the names")
            val file = File(root, "far.flac")
            file.writeBytes(disc)
            val tags = readTags(file = file)
            assertEquals("Far In", tags.title)
            assertEquals("Deep", tags.artist)
            assertContentEquals(cover, tags.artwork?.bytes)

            val tagged = File(root, "far.mp3")
            tagged.writeBytes(id3(title = "Long Tag", pictures = listOf(Triple(3, "image/jpeg", cover))))
            assertEquals("Long Tag", readTags(file = tagged).title)
            assertContentEquals(cover, readTags(file = tagged).artwork?.bytes)

            // Small files read the same either way.
            val small = File(root, "small.flac")
            small.writeBytes(flac(title = "Near"))
            assertEquals(readTags(prefix = small.readBytes()), readTags(file = small))
            // Nothing to read is no tags, not a fault.
            val empty = File(root, "empty.flac")
            empty.writeBytes(ByteArray(0))
            assertEquals(AudioTags(), readTags(file = empty))
            assertEquals(AudioTags(), readTags(file = File(root, "missing.flac")))
            empty.writeBytes("fLaC".toByteArray())
            assertEquals(AudioTags(), readTags(file = empty))
            empty.writeBytes("ID3".toByteArray() + byteArrayOf(3, 0, 0, 0x7F, 0x7F, 0x7F, 0x7F))
            assertEquals(AudioTags(), readTags(file = empty))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testTheOlderTagLayoutIsRead() {
        val picture = jpeg(side = 40)
        fun frame(id: String, body: ByteArray): ByteArray =
            id.toByteArray() + bytesOf(body.size shr 16 and 0xFF, body.size shr 8 and 0xFF, body.size and 0xFF) + body
        fun text(id: String, value: String): ByteArray = frame(id, bytesOf(0) + value.toByteArray())
        var frames = text("TT2", "Everybody Wants to Rule the World") + text("TP1", "Tears for Fears")
        frames += text("TAL", "Songs from the Big Chair") + text("TRK", "3/8") + text("TPA", "1/1")
        frames += frame("PIC", bytesOf(0) + "JPG".toByteArray() + bytesOf(3, 0) + picture)
        val size = frames.size
        val header = "ID3".toByteArray() + bytesOf(2, 0, 0, size shr 21 and 0x7F, size shr 14 and 0x7F, size shr 7 and 0x7F, size and 0x7F)
        val tags = readTags(prefix = header + frames + bytesOf(0xFF, 0xFB))
        assertEquals("Everybody Wants to Rule the World", tags.title)
        assertEquals("Tears for Fears", tags.artist)
        assertEquals("Songs from the Big Chair", tags.album)
        assertEquals(3, tags.trackNumber)
        assertEquals(1, tags.disc)
        assertEquals("image/jpeg", tags.artwork?.mime)
        assertContentEquals(picture, tags.artwork?.bytes)
        // Cut short, it gives what it has and stops.
        for (cut in listOf(10, 11, 17, 40, header.size + frames.size - 1)) {
            readTags(prefix = (header + frames).prefix(cut))
        }
    }

    @Test fun testCoversAreKeptAtTheSizeTheScreenShowsThem() {
        val root = Fixture.makeRoot()
        try {
            val store = LibraryStore(root)
            val large = jpeg(side = 1400)
            val file = File(root, "large.flac")
            file.writeBytes(flac(title = "Large", pictures = listOf(Triple(3, "image/jpeg", large))))
            val id = assertNotNull(store.import(listOf(ImportSource(relativePath = "large.flac", modifiedAtMillis = 1, file = file))).added.firstOrNull())
            val kept = assertNotNull(store.artwork(id))
            val size = assertNotNull(pixelSize(kept.bytes))
            assertEquals(600, maxOf(size.width, size.height))
            assertTrue(kept.bytes.size < large.size / 2)
            assertEquals("image/jpeg", kept.mime)
            // A small picture is not touched, and neither is something that is not a picture.
            val small = assertNotNull(EmbeddedArtwork.of(mime = "image/jpeg", bytes = jpeg(side = 300)))
            assertEquals(small, shrunkCover(small))
            val odd = assertNotNull(EmbeddedArtwork.of(mime = "image/png", bytes = ByteArray(500_000) { 7 }))
            assertEquals(odd, shrunkCover(odd))
            // The song's own file still holds the original.
            assertContentEquals(large, readTags(file = store.fileURL(id)).artwork?.bytes)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testCoversAnOlderLibraryLostAreFoundAgainWithoutSlowingTheOpen() {
        val root = Fixture.makeRoot()
        try {
            val picture = jpeg(side = 90)
            val sources = mutableListOf<ImportSource>()
            for ((index, name) in listOf("dropped", "refused", "bare").withIndex()) {
                val file = File(root, "$name.flac")
                file.writeBytes(flac(title = name, pictures = if (name == "bare") emptyList() else listOf(Triple(3, "image/jpeg", picture))))
                sources += ImportSource(relativePath = "$name.flac", modifiedAtMillis = index.toLong(), file = file)
            }
            val library = File(root, "library")
            val store = LibraryStore(library)
            val ids = store.import(sources).added
            assertEquals(3, ids.size)
            assertTrue(store.artworkBacklog().isEmpty())
            store.close()

            // Put it in the state the first version left a library in: one cover pushed out to make
            // room, one ruled out by the reader, and no mark that the files were looked at again.
            val index = SQL(File(library, "index.sqlite").path)
            index.run("DELETE FROM artwork WHERE track_id = ?", listOf(Bind.Text(ids[0].rawValue)))
            Files.delete(File(File(library, "art"), ids[0].rawValue).toPath())
            index.run("UPDATE artwork SET mime = 'none', byte_length = 0 WHERE track_id = ?", listOf(Bind.Text(ids[1].rawValue)))
            index.run("DELETE FROM meta WHERE key = 'art_reader'")
            index.close()

            val reopened = LibraryStore(library)
            // Opening does not read the files. It lists them for the app to read in the background.
            assertNull(reopened.artwork(ids[0]))
            assertNull(reopened.artwork(ids[1]))
            val backlog = reopened.artworkBacklog()
            assertEquals(ids.toSet(), backlog.map { it.id }.toSet())
            for (item in backlog) {
                reopened.settleArtwork(readTags(file = item.file).artwork, item.id)
            }
            assertContentEquals(picture, reopened.artwork(ids[0])?.bytes)
            assertContentEquals(picture, reopened.artwork(ids[1])?.bytes)
            assertNull(reopened.artwork(ids[2]))
            assertTrue(reopened.artworkBacklog().isEmpty())
            // A track that is not in the library is not given a cover.
            reopened.settleArtwork(EmbeddedArtwork.of(mime = "image/jpeg", bytes = picture), assertNotNull(TrackID.of("stranger")))
            assertNull(reopened.artwork(assertNotNull(TrackID.of("stranger"))))
            reopened.close()
            // The second look happens once.
            val third = LibraryStore(library)
            assertTrue(third.artworkBacklog().isEmpty())
            assertContentEquals(picture, third.artwork(ids[1])?.bytes)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testCoverSearchFallsBackToThePlainTitleAndTheFirstArtist() {
        assertEquals("Songs From The Big Chair", plainAlbumTitle("Songs From The Big Chair (Deluxe Edition)"))
        assertEquals("The Hurting", plainAlbumTitle("The Hurting [2013 Remaster]"))
        assertEquals("As I Am", plainAlbumTitle("As I Am (Expanded Edition) [Explicit]"))
        assertEquals("Girl on Fire (Remixes)", plainAlbumTitle("Girl on Fire (Remixes) - EP"))
        assertEquals("The Wall", plainAlbumTitle("The Wall (Disc 2)"))
        assertEquals("The Wall", plainAlbumTitle("The Wall [CD1]"))
        assertEquals("Abbey Road", plainAlbumTitle("Abbey Road - Remastered"))
        // What is part of the name stays.
        for (title in listOf("Tears Roll Down (Greatest Hits 82-92)", "Unplugged (Live)", "(What's the Story) Morning Glory?", "EP", "(Deluxe)", "The Singles Collection", "Mezzanine")) {
            assertEquals(title, plainAlbumTitle(title))
        }
        assertEquals("", plainAlbumTitle("  "))

        assertEquals("Alicia Keys", leadArtist("Alicia Keys feat. Jay-Z"))
        assertEquals("JAY-Z", leadArtist("JAY-Z Featuring Alicia Keys"))
        assertEquals("Alicia Keys", leadArtist("Alicia Keys; Maxwell"))
        assertEquals("Alicia Keys", leadArtist("Alicia Keys (feat. Miguel)"))
        for (name in listOf("Tears for Fears", "Simon & Garfunkel", "AC/DC", "Earth, Wind & Fire", "feat. Nobody", "")) {
            assertEquals(name, leadArtist(name))
        }

        fun queries(artist: String, album: String): List<String> =
            coverLookupURLs(artist = artist, album = album).mapNotNull { queryItem(it, "query") }
        assertEquals(listOf(
            "releasegroup:\"Girl On Fire (Deluxe Version)\" AND artist:\"Alicia Keys feat. Nicki Minaj\"",
            "releasegroup:\"Girl On Fire (Deluxe Version)\" AND artist:\"Alicia Keys\"",
            "releasegroup:\"Girl On Fire\" AND artist:\"Alicia Keys feat. Nicki Minaj\"",
            "releasegroup:\"Girl On Fire\" AND artist:\"Alicia Keys\"",
            "release:\"Girl On Fire\" AND artist:\"Alicia Keys\"",
            "releasegroup:(girl AND on AND fire) AND artist:\"Alicia Keys\"",
            "releasegroup:\"Girl On Fire\" AND artist:\"Various Artists\"",
        ), queries("Alicia Keys feat. Nicki Minaj", "Girl On Fire (Deluxe Version)"))
        // A plain title and a plain name are asked for once as written, then among releases, as
        // loose words, and as a collection.
        assertEquals(listOf(
            "releasegroup:\"The Hurting\" AND artist:\"Tears for Fears\"",
            "release:\"The Hurting\" AND artist:\"Tears for Fears\"",
            "releasegroup:(the AND hurting) AND artist:\"Tears for Fears\"",
            "releasegroup:\"The Hurting\" AND artist:\"Various Artists\"",
        ), queries("Tears for Fears", "The Hurting"))
        // A span of years is punctuated differently there, so the loose form leaves it out.
        assertTrue(queries("Tears for Fears", "Tears Roll Down (Greatest Hits 82-92)").contains(
            "releasegroup:(tears AND roll AND down AND greatest AND hits) AND artist:\"Tears for Fears\""))
        // One word is too little for the loose form, and for a collection by anyone.
        assertEquals(listOf("releasegroup:\"HERE\" AND artist:\"Alicia Keys\"", "release:\"HERE\" AND artist:\"Alicia Keys\""), queries("Alicia Keys", "HERE"))
        assertFalse(queries("The Beatles", "1962-1966").any { it.contains("releasegroup:(") })
        assertTrue(coverLookupURLs(artist = "Anyone", album = " ").isEmpty())
        assertTrue(coverLookupURLs(artist = "A feat. B", album = "C (Deluxe)").all { URI(it).host == "musicbrainz.org" && URI(it).scheme == "https" })

        val reply = """{"release-groups":[{"id":"single","score":100,"primary-type":"Single"},{"id":"weak","score":60,"primary-type":"Album"},{"id":"album","score":95,"primary-type":"Album"},{"id":"untyped","score":91}]}""".toByteArray()
        assertEquals(listOf("album", "single", "untyped"), parseReleaseGroupIDs(reply))
        assertEquals(emptyList(), parseReleaseGroupIDs("oops".toByteArray()))
        assertEquals(emptyList(), parseReleaseGroupIDs("""{"release-groups":[]}""".toByteArray()))
    }

    // MARK: A line too long for the screen

    @Test fun testALongLineWaitsThenSlidesRoundToWhereItBegan() {
        val line = Marquee(text = 300.0, box = 180.0, gap = 40.0, speed = 30.0, hold = 1.0, ramp = 0.35)
        assertTrue(line.overflows)
        assertEquals(340.0, line.lap)
        // It stands still for the first second.
        assertEquals(0.0, line.offset(0.0))
        assertEquals(0.0, line.offset(0.99))
        assertTrue(line.offset(1.3) > 0)
        // Then it moves one way, without a jump, and no faster than its pace.
        val travel = 340.0 / 30 + 0.35
        var last = 0.0
        var time = 1.0
        while (time < 1 + travel) {
            val now = line.offset(time)
            assertTrue(now >= last - 1e-9, "went backwards at $time")
            assertTrue(now - last <= 30.0 / 60 + 1e-6, "jumped at $time")
            last = now
            time += 1.0 / 60
        }
        // One lap puts the second copy of the line exactly where the first one was.
        assertEquals(340.0, line.offset(1 + travel - 1e-6), 0.001)
        // Then it waits again, and goes again.
        assertEquals(0.0, line.offset(1 + travel + 0.5))
        assertTrue(line.offset(2 * (1 + travel) - 2) > 0)

        // A line that fits never moves.
        val short = Marquee(text = 100.0, box = 180.0, gap = 40.0, speed = 30.0)
        assertFalse(short.overflows)
        assertEquals(0.0, short.offset(5.0))
        assertFalse(Marquee(text = 180.2, box = 180.0, gap = 40.0, speed = 30.0).overflows)
        // Nonsense in is a line standing still, not a fault.
        assertEquals(0.0, Marquee(text = Double.NaN, box = 180.0, gap = 40.0, speed = 30.0).offset(5.0))
        assertEquals(0.0, Marquee(text = 300.0, box = 0.0, gap = 40.0, speed = 30.0).offset(5.0))
        assertEquals(0.0, Marquee(text = 300.0, box = 180.0, gap = 40.0, speed = 0.0).offset(5.0))
        assertEquals(0.0, line.offset(-3.0))
        assertEquals(0.0, line.offset(Double.POSITIVE_INFINITY))
        assertEquals(30.0, Marquee(text = 300.0, box = 180.0, gap = -9.0, speed = 30.0, hold = -1.0, ramp = -1.0).offset(1.0), 0.001)
    }

    // MARK: Playlists

    @Test fun testUnplayedIsEverySongNotHeardYet() {
        val tracks = (0 until 120).map { sampleTrack(id = "t$it", title = "Song $it") }
        var history: PlayHistory = emptyMap()
        assertEquals(120, smartPlaylist(SmartPlaylist.unplayed, tracks = tracks, history = history, day = 20_000).size)
        history = recordPlay(history, track = tracks[100].id, atMillis = 1)
        val left = smartPlaylist(SmartPlaylist.unplayed, tracks = tracks, history = history, day = 20_000)
        assertEquals(119, left.size)
        assertFalse(left.any { it.id == tracks[100].id })
        // The lists that are a "top" or a "latest" stay short.
        assertEquals(50, smartPlaylist(SmartPlaylist.recentlyAdded, tracks = tracks, history = history, day = 20_000).size)
        assertEquals(25, smartPlaylist(SmartPlaylist.todaysMix, tracks = tracks, history = history, day = 20_000).size)
    }
}

// MARK: Fixtures built in memory

/**
 * The JVM heap in use, in bytes, in place of the phys_footprint Mach reports on the iPhone: what
 * this process holds alive is what the copy has to keep small.
 */
internal fun memoryFootprint(): Long {
    val runtime = Runtime.getRuntime()
    return runtime.totalMemory() - runtime.freeMemory()
}

internal fun writeFile(url: File, megabytes: Int) {
    FileOutputStream(url).use { handle ->
        val block = "fLaC".toByteArray() + ByteArray(1024 * 1024 - 4) { (it * 31).toByte() }
        repeat(megabytes) { handle.write(block) }
    }
}

/** A square JPEG with enough detail in it that it does not compress to nothing. */
internal fun jpeg(side: Int): ByteArray {
    val image = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
    var seed = 0x9E37_79B9L.toInt()
    for (index in 0 until side * side) {
        seed = seed * 1_664_525 + 1_013_904_223
        val x = index % side
        val y = index / side
        val red = ((x * 255 / side) xor (seed ushr 27)) and 0xFF
        val green = ((y * 255 / side) xor (seed ushr 26 and 31)) and 0xFF
        val blue = (seed ushr 24) and 0xFF
        image.setRGB(x, y, (red shl 16) or (green shl 8) or blue)
    }
    val out = ByteArrayOutputStream()
    val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
    try {
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            val parameters = writer.defaultWriteParam
            parameters.compressionMode = ImageWriteParam.MODE_EXPLICIT
            parameters.compressionQuality = 0.9f
            writer.write(null, IIOImage(image, null, null), parameters)
        }
    } finally {
        writer.dispose()
    }
    return out.toByteArray()
}

internal fun pixelSize(data: ByteArray): PictureSize? = ImageIOPictures.size(data)

private fun big(value: Int, bytes: Int): ByteArray = ByteArray(bytes) { (value shr (8 * (bytes - 1 - it))).toByte() }

private fun little(value: Int): ByteArray = ByteArray(4) { (value shr (8 * it)).toByte() }

private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

private fun ByteArray.prefix(count: Int): ByteArray = copyOf(minOf(count, size))

/** A query item's value, as `URLComponents.queryItems` gives it: percent-decoded, a "+" left as it is. */
private fun queryItem(url: String, name: String): String? {
    val query = URI(url).rawQuery ?: return null
    for (part in query.split('&')) {
        val equals = part.indexOf('=')
        val key = if (equals < 0) part else part.substring(0, equals)
        if (URLDecoder.decode(key.replace("+", "%2B"), Charsets.UTF_8) != name) continue
        return if (equals < 0) "" else URLDecoder.decode(part.substring(equals + 1).replace("+", "%2B"), Charsets.UTF_8)
    }
    return null
}

/**
 * A FLAC file's metadata: stream info, any pictures placed first, comments, then the rest.
 * `pictures` are (picture type, type label, bytes). Type 3 is the front cover.
 */
internal fun flac(
    title: String,
    artist: String = "Artist",
    album: String = "Album",
    pictures: List<Triple<Int, String, ByteArray>> = emptyList(),
    picturesFirst: Boolean = false,
    padding: Int = 0,
): ByteArray {
    val blocks = mutableListOf<Pair<Int, ByteArray>>(0 to ByteArray(34))
    var comment = little(4) + "test".toByteArray()
    val rows = listOf("TITLE=$title", "ARTIST=$artist", "ALBUM=$album")
    comment += little(rows.size)
    for (row in rows) comment += little(row.toByteArray().size) + row.toByteArray()
    val art = pictures.map { (kind, mime, bytes) ->
        var body = big(kind, bytes = 4) + big(mime.toByteArray().size, bytes = 4) + mime.toByteArray() + big(0, bytes = 4)
        body += big(0, bytes = 16) + big(bytes.size, bytes = 4) + bytes
        6 to body
    }
    if (picturesFirst) blocks += art
    blocks += 4 to comment
    if (!picturesFirst) blocks += art
    if (padding > 0) blocks += 1 to ByteArray(padding)
    val out = ByteArrayOutputStream()
    out.write("fLaC".toByteArray())
    for ((index, block) in blocks.withIndex()) {
        out.write(block.first or (if (index == blocks.size - 1) 0x80 else 0))
        out.write(big(block.second.size, bytes = 3) + block.second)
    }
    // Something after the metadata, standing in for audio.
    return out.toByteArray() + ByteArray(256) { 0xAA.toByte() }
}

private fun synchsafe(value: Int): ByteArray =
    bytesOf(value shr 21 and 0x7F, value shr 14 and 0x7F, value shr 7 and 0x7F, value and 0x7F)

/** An ID3v2.3 tag in front of a little audio. `pictures` are (picture type, type label, bytes). */
internal fun id3(title: String, artist: String = "Artist", album: String = "Album", pictures: List<Triple<Int, String, ByteArray>> = emptyList()): ByteArray {
    fun frame(id: String, body: ByteArray): ByteArray = id.toByteArray() + big(body.size, bytes = 4) + bytesOf(0, 0) + body
    fun text(id: String, value: String): ByteArray = frame(id, bytesOf(3) + value.toByteArray())
    var frames = text("TIT2", title) + text("TPE1", artist) + text("TALB", album)
    for ((kind, mime, bytes) in pictures) {
        frames += frame("APIC", bytesOf(0) + mime.toByteArray() + bytesOf(0, kind, 0) + bytes)
    }
    return "ID3".toByteArray() + bytesOf(3, 0, 0) + synchsafe(frames.size) + frames + bytesOf(0xFF, 0xFB, 0x90, 0x00)
}
