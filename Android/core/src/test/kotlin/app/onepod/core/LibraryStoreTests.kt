package app.onepod.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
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
import kotlin.test.fail

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/LibraryStoreTests.swift.

class LibraryStoreTests {
    // The iPhone always has ImageIO to shrink covers with. Here the tests install javax.imageio.
    @BeforeTest fun installPictures() = installImageIOPictures()

    @AfterTest fun removePictures() { Pictures.installed = null }

    @Test fun testImportsRealMP3AndFLACAndKeepsBytesAcrossRestart() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val report = store.import(listOf(
            source("Rips/glass.mp3", file = "glass.mp3", modified = 1000),
            source("Rips/orbit.flac", file = "orbit.flac", modified = 2000),
        ))
        assertEquals(2, report.added.size)
        assertEquals("2 added", importNotice(report))
        val tracks = store.ownedTracks()
        assertEquals(setOf(AudioFormat.mp3, AudioFormat.flac), tracks.map { it.format }.toSet())
        assertEquals(listOf("glass", "orbit"), tracks.map { it.title }.sorted())
        assertTrue(tracks.all { it.collection == CollectionKind.owned && it.available })
        assertFalse(tracks.any { track -> DemoCatalog.records.map { it.id }.contains(track.id.rawValue) })
        for (track in tracks) {
            val stored = store.fileURL(track.id).readBytes()
            val originalName = if (track.format == AudioFormat.mp3) "glass.mp3" else "orbit.flac"
            val original = File(Fixture.audio, originalName).readBytes()
            assertContentEquals(original, stored)
        }
        val ids = tracks.map { it.id }.toSet()
        store.saveCheckpoint(PlaybackCheckpoint(collection = CollectionKind.owned, trackID = tracks[0].id, position = 4.5, wasPlaying = true))
        store.close()
        val reopened = LibraryStore(root)
        assertEquals(ids, reopened.ownedTracks().map { it.id }.toSet())
        val checkpoint = reopened.loadCheckpoint()
        assertEquals(tracks[0].id, checkpoint?.trackID)
        assertEquals(4.5, checkpoint?.position)
        assertEquals(true, checkpoint?.wasPlaying)
        assertEquals(CollectionKind.owned, reopened.loadCollection())
        val demo = DemoCatalog.tracks(audioDirectory = Fixture.audio)
        assertEquals(listOf("orbit", "glass", "drift"), demo.map { it.id.rawValue })
        assertTrue(demo.all { it.collection == CollectionKind.demo && it.available })
    }

    @Test fun testDuplicateImportReportsTheSameID() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val file = source("glass.mp3", file = "glass.mp3", modified = 50)
        val first = store.import(listOf(file))
        val second = store.import(listOf(file))
        assertEquals(first.added, second.duplicates)
        assertEquals(1, store.ownedTracks().size)
        // A new modification time on the same bytes is still the same file.
        val renamedTime = ImportSource(relativePath = "glass.mp3", modifiedAtMillis = 99, file = file.file)
        val third = store.import(listOf(renamedTime))
        assertEquals(first.added, third.duplicates)
        // Another file at that path is another track.
        val replaced = ImportSource(relativePath = "glass.mp3", modifiedAtMillis = 120, file = File(Fixture.audio, "orbit.flac"))
        val fourth = store.import(listOf(replaced))
        assertEquals(1, fourth.added.size)
        assertEquals(2, store.ownedTracks().size)
        assertNotEquals(first.added[0], fourth.added[0])
    }

    @Test fun testTheSameFileUnderAnotherPathIsAlreadyInTheLibrary() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        // A folder added from Nextcloud, then the folder above it: the same file, one level deeper.
        val first = store.import(listOf(source("Rips/glass.mp3", file = "glass.mp3", modified = 10)))
        val second = store.import(listOf(source("Music/Rips/glass.mp3", file = "glass.mp3", modified = 20)))
        assertEquals(first.added, second.duplicates)
        assertEquals("1 already in your collection", importNotice(second))
        assertEquals(first.added, store.ownedTracks().map { it.id })

        // A song from Nextcloud, and the same song kept from the music server, filed by its names.
        val shout = AudioTags(title = "Shout", artist = "Tears for Fears", album = "Songs from the Big Chair", disc = 1, trackNumber = 1)
        val flac = File(Fixture.audio, "orbit.flac")
        val cloud = store.import(listOf(ImportSource(relativePath = "Big Chair/01 Shout.flac", modifiedAtMillis = 5, file = flac, tags = shout)))
        assertEquals(1, cloud.added.size)
        val kept = store.import(listOf(ImportSource(relativePath = "Tears for Fears/Songs from the Big Chair/01 Shout.flac", modifiedAtMillis = 0, file = flac, tags = shout)))
        assertEquals(cloud.added, kept.duplicates)
        // Other bytes with the same names are another file, and so are the same bytes named otherwise.
        val mp3 = File(Fixture.audio, "glass.mp3")
        assertEquals(1, store.import(listOf(ImportSource(relativePath = "Big Chair/01 Shout.mp3", modifiedAtMillis = 5, file = mp3, tags = shout))).added.size)
        val live = shout.copy(title = "Shout (Live)")
        assertEquals(1, store.import(listOf(ImportSource(relativePath = "Live/01 Shout.flac", modifiedAtMillis = 5, file = flac, tags = live))).added.size)
        assertEquals(4, store.ownedTracks().size)

        // When the library's own file is gone, the new one is not turned away.
        assertTrue(store.fileURL(first.added[0]).delete())
        val again = store.import(listOf(source("Elsewhere/Rips/glass.mp3", file = "glass.mp3", modified = 30)))
        assertEquals(1, again.added.size)
        assertEquals(again.added, store.ownedTracks().filter { it.title == "glass" && it.available }.map { it.id })
    }

    @Test fun testAFileAlreadyInTheLibraryTakesTheCoverItCameWith() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val first = assertNotNull(store.import(listOf(source("Rips/glass.mp3", file = "glass.mp3", modified = 10))).added.firstOrNull())
        assertEquals(false, store.hasArtwork(first))
        // Picked again from the folder above, where a cover lies beside it.
        val picture = assertNotNull(EmbeddedArtwork.of("", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)))
        val tags = readTags(file = File(Fixture.audio, "glass.mp3")).copy(artwork = picture)
        val again = store.import(listOf(ImportSource(relativePath = "Music/Rips/glass.mp3", modifiedAtMillis = 10, file = File(Fixture.audio, "glass.mp3"), tags = tags)))
        assertEquals(listOf(first), again.duplicates)
        assertEquals(true, store.hasArtwork(first))
    }

    @Test fun testInterruptedImportRecoversOrDisappears() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val file = source("orbit.flac", file = "orbit.flac", modified = 7)
        assertFailsWith<Throwable> { store.importSources(listOf(file), crashAt = CrashPoint.afterPartial) }.let { error ->
            assertEquals(LibraryError.Interrupted, error as? LibraryError)
        }
        store.recover()
        assertEquals(0, store.ownedTracks().size)
        val incoming = File(root, "incoming").list()!!.toList()
        assertTrue(incoming.isEmpty())

        assertFailsWith<Throwable> { store.importSources(listOf(file), crashAt = CrashPoint.afterInsert) }.let { error ->
            assertEquals(LibraryError.Interrupted, error as? LibraryError)
        }
        store.recover()
        val tracks = store.ownedTracks()
        assertEquals(1, tracks.size)
        assertTrue(tracks[0].available)
        val stored = store.fileURL(tracks[0].id).readBytes()
        assertContentEquals(file.file.readBytes(), stored)
        store.recover()
        assertEquals(tracks.map { it.id }, store.ownedTracks().map { it.id })

        val again = store.import(listOf(file))
        assertEquals(listOf(tracks[0].id), again.duplicates)
    }

    @Test fun testPromoteCrashStillFinishesOnRecover() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val file = source("glass.mp3", file = "glass.mp3", modified = 8)
        assertFailsWith<Throwable> { store.importSources(listOf(file), crashAt = CrashPoint.afterPromote) }
        store.recover()
        val tracks = store.ownedTracks()
        assertEquals(1, tracks.size)
        assertContentEquals(file.file.readBytes(), store.fileURL(tracks[0].id).readBytes())
    }

    @Test fun testStorageFullKeepsTheCommittedFileAndNamesTheFailure() {
        val root = Fixture.makeRoot()
        val staging = FailAfter(base = POSIXFileStaging(root), failAt = 2)
        val store = LibraryStore(root, files = staging, mintID = ::mint)
        val report = store.import(listOf(
            source("glass.mp3", file = "glass.mp3", modified = 1),
            source("orbit.flac", file = "orbit.flac", modified = 2),
        ))
        assertEquals(1, report.added.size)
        assertEquals(listOf("orbit.flac"), report.failures.map { it.filename })
        assertEquals(listOf(ImportFailureReason.noSpace), report.failures.map { it.reason })
        assertTrue(importNotice(report).contains("storage full for orbit.flac"))
        val tracks = store.ownedTracks()
        assertEquals(1, tracks.size)
        assertEquals(277985, store.fileURL(tracks[0].id).readBytes().size)
    }

    @Test fun testMissingOwnedFileKeepsTheIDButIsNotPlayable() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val file = source("glass.mp3", file = "glass.mp3", modified = 3)
        val id = assertNotNull(store.import(listOf(file)).added.firstOrNull())
        val url = store.fileURL(id)
        Files.delete(url.toPath())
        store.close()
        val reopened = LibraryStore(root)
        val track = assertNotNull(reopened.ownedTracks().firstOrNull())
        assertEquals(id, track.id)
        assertFalse(track.available)
        assertFailsWith<Throwable> { reopened.fileURL(id) }
    }

    @Test fun testAnEmptyLibraryInMemoryStandsInForOneThatCannotOpen() {
        // Where the library's folder should be there is a file: the library on disk cannot open.
        val parent = Fixture.makeRoot()
        val blocked = File(parent, "1Pod")
        blocked.writeText("not a folder")
        assertFailsWith<Throwable> { LibraryStore(blocked) }

        val spare = File(System.getProperty("java.io.tmpdir"), "1Pod-unopened")
        spare.deleteRecursively()
        val stand = LibraryStore.inMemory()
        assertEquals(emptyList(), stand.ownedTracks())
        assertNull(stand.loadCheckpoint())
        assertEquals(PlayerSettings(), stand.loadSettings())
        // What is set while the app runs is held, in memory only.
        stand.saveSettings(PlayerSettings().copy(shuffle = ShuffleMode.songs))
        assertEquals(ShuffleMode.songs, stand.loadSettings().shuffle)
        assertFalse(spare.exists(), "nothing is written to disk")
        assertEquals("not a folder", blocked.readText(), "what stood in the way is left as it was")
        assertEquals(emptyList(), LibraryStore.inMemory().ownedTracks(), "each is empty, whatever another held")
    }

    @Test fun testUnsupportedFileAndFolderListing() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val text = File(root, "notes.txt")
        text.writeBytes("nope".toByteArray())
        val report = store.import(listOf(ImportSource(relativePath = "notes.txt", modifiedAtMillis = 1, file = text)))
        assertEquals(listOf(ImportFailureReason.unsupportedType), report.failures.map { it.reason })
        assertTrue(store.ownedTracks().isEmpty())

        val folder = File(root, "Album")
        Files.createDirectories(folder.toPath())
        File(folder, "glass.mp3").writeBytes(File(Fixture.audio, "glass.mp3").readBytes())
        File(folder, ".hidden.mp3").writeBytes("x".toByteArray())
        val link = File(folder, "linked.mp3")
        Files.createSymbolicLink(link.toPath(), File(folder, "glass.mp3").toPath())
        val nested = File(folder, "nested")
        Files.createDirectories(nested.toPath())
        File(nested, "orbit.flac").writeBytes(File(Fixture.audio, "orbit.flac").readBytes())
        val listed = audioFiles(folder).map { libraryRelativePath(root = folder, file = it) }
        assertEquals(listOf("Album/glass.mp3", "Album/nested/orbit.flac"), listed)

        val staged = stageCopy(of = File(folder, "glass.mp3"), into = File(root, "tmp"))
        assertContentEquals(File(folder, "glass.mp3").readBytes(), staged.readBytes())
        assertTrue(File(folder, "glass.mp3").exists())
    }

    @Test fun testFolderListingDoesNotFollowADirectoryLinkOrDropLaterFolders() {
        val root = Fixture.makeRoot()
        val outside = File(root, "Outside")
        Files.createDirectories(outside.toPath())
        File(outside, "far.mp3").writeBytes(File(Fixture.audio, "glass.mp3").readBytes())

        val folder = File(root, "Album")
        Files.createDirectories(folder.toPath())
        Files.createSymbolicLink(File(folder, "away").toPath(), outside.toPath())
        for (name in listOf("disc1", "disc2")) {
            val disc = File(folder, name)
            Files.createDirectories(disc.toPath())
            File(disc, "orbit.flac").writeBytes(File(Fixture.audio, "orbit.flac").readBytes())
        }
        val listed = audioFiles(folder).map { libraryRelativePath(root = folder, file = it) }
        assertEquals(listOf("Album/disc1/orbit.flac", "Album/disc2/orbit.flac"), listed)
    }

    /**
     * About the repository rather than the core: the browser player's storage keys, the iPhone
     * app's bundle id, and no web view in the iPhone app. The same files are read as in Swift.
     */
    @Test fun testWebStorageKeysStayPut() {
        val source = File(Fixture.root, "Source/player.js").readText()
        assertTrue(source.contains("indexedDB.open('newp3-files'"))
        assertTrue(source.contains("localStorage.getItem('newp3.'"))
        val project = File(Fixture.root, "iOS/1Pod.xcodeproj/project.pbxproj").readText()
        assertTrue(project.contains("app.1pod.player"))
        val ios = File(Fixture.root, "iOS/1Pod")
        if (!ios.isDirectory) fail("missing iOS sources")
        for (url in ios.walk().filter { it.extension == "swift" }) {
            val text = url.readText()
            assertFalse(text.contains("WKWebView"), url.name)
            assertFalse(text.contains("import WebKit"), url.name)
        }
    }

    @Test fun testFixturesKeepOriginalBytesNamesAndFolderBrowsing() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val tagged = libraryFixture("tagged.mp3")
        val untagged = libraryFixture("untagged.mp3")
        val damaged = libraryFixture("damaged.mp3")
        val originals = listOf(tagged, untagged, damaged).map { it.readBytes() }
        val report = store.import(listOf(
            ImportSource(relativePath = "Rips/tagged.mp3", modifiedAtMillis = 10, file = tagged),
            ImportSource(relativePath = "Night/untagged.mp3", modifiedAtMillis = 11, file = untagged),
            ImportSource(relativePath = "Bad/damaged.mp3", modifiedAtMillis = 12, file = damaged),
        ))
        assertEquals(3, report.added.size)
        assertEquals(originals.map { it.toList() }, listOf(tagged, untagged, damaged).map { it.readBytes().toList() })
        val tracks = store.ownedTracks()
        // Dictionary(uniqueKeysWithValues:) stops on a repeated key.
        val byPath = tracks.associateBy { it.relativePath }.also { check(it.size == tracks.size) }
        val taggedTrack = assertNotNull(byPath["Rips/tagged.mp3"])
        assertEquals("Glass Hours", taggedTrack.title)
        assertEquals("Sora Vale", taggedTrack.artist)
        assertEquals("Crosslight", taggedTrack.album)
        assertEquals(1, taggedTrack.disc)
        assertEquals(4, taggedTrack.trackNumber)
        assertEquals(AudioFormat.mp3, taggedTrack.format)
        assertContentEquals(originals[0], store.fileURL(taggedTrack.id).readBytes())
        val loose = assertNotNull(byPath["Night/untagged.mp3"])
        assertEquals("untagged", loose.title)
        assertEquals("Unknown artist", loose.artist)
        assertEquals("Night", loose.album)
        assertEquals("Night", loose.folder)
        val broken = assertNotNull(byPath["Bad/damaged.mp3"])
        assertEquals("damaged", broken.title)
        assertEquals("Bad", broken.folder)
        assertContentEquals(originals[2], store.fileURL(broken.id).readBytes())
        val folders = menuRows(page = Page.Folders(index = 0), tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings())
        assertTrue(folders.any { it.action == MenuAction.OpenFolder("Night") })
        val night = menuRows(page = Page.Folder("Night", index = 0), tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings())
        assertEquals(listOf("untagged"), night.map { it.title })
        val tags = readTags(prefix = tagged.readBytes())
        assertEquals("Glass Hours", tags.title)
        assertNull(tags.artwork)
        assertNull(EmbeddedArtwork.of(mime = "image/png", bytes = ByteArray(EmbeddedArtwork.maxBytes)))
        assertNull(EmbeddedArtwork.of(mime = "text/plain", bytes = byteArrayOf(1, 2, 3)))
        assertNotNull(EmbeddedArtwork.of(mime = "image/png", bytes = ByteArray(EmbeddedArtwork.maxBytes - 1)))
    }

    @Test fun testFLACArtAndMultiDiscOrder() {
        val cover = libraryFixture("cover.png").readBytes()
        val flac = libraryFixture("embedded-art.flac").readBytes()
        val tags = readTags(prefix = flac)
        assertEquals("Low Orbit", tags.title)
        assertEquals("Phase Index", tags.artist)
        assertEquals("Soft Relay", tags.album)
        assertEquals("image/png", tags.artwork?.mime)
        assertContentEquals(cover, tags.artwork?.bytes)
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val report = store.import(listOf(
            ImportSource(relativePath = "Two Sides/disc1.mp3", modifiedAtMillis = 1, file = libraryFixture("disc1.mp3")),
            ImportSource(relativePath = "Two Sides/disc2.mp3", modifiedAtMillis = 2, file = libraryFixture("disc2.mp3")),
            ImportSource(relativePath = "Art/embedded-art.flac", modifiedAtMillis = 3, file = libraryFixture("embedded-art.flac")),
        ))
        assertEquals(3, report.added.size)
        val tracks = store.ownedTracks()
        assertContentEquals(flac, store.fileURL(tracks.first { it.format == AudioFormat.flac }.id).readBytes())
        val album = assertNotNull(groupAlbums(tracks).firstOrNull { it.title == "Two Sides" })
        assertEquals(listOf("Side A", "Side B"), album.tracks.map { it.title })
        assertEquals(listOf(1, 2), album.tracks.map { it.disc })
        assertEquals(listOf("Two Sides/disc1.mp3", "Two Sides/disc2.mp3"), album.tracks.map { it.relativePath })
    }

    @Test fun testArtworkCacheKeepsThePictureAndDropsTheOldest() {
        val root = Fixture.makeRoot()
        val budget = ArtworkBudget(totalBytes = 100)
        val store = LibraryStore(root, files = POSIXFileStaging(root), mintID = ::mint, artworkBudget = budget)
        val small = assertNotNull(EmbeddedArtwork.of(mime = "image/png", bytes = ByteArray(60) { 7 }))
        val first = assertNotNull(TrackID.of("art-a"))
        val second = assertNotNull(TrackID.of("art-b"))
        assertTrue(store.storeArtwork(small, first, addedAtMillis = 1))
        assertTrue(store.storeArtwork(small, second, addedAtMillis = 2))
        assertNull(store.artwork(first))
        assertEquals(60, store.artwork(second)?.bytes?.size)
        val larger = assertNotNull(EmbeddedArtwork.of(mime = "image/png", bytes = ByteArray(80) { 8 }))
        val third = assertNotNull(TrackID.of("art-c"))
        assertTrue(store.storeArtwork(larger, third, addedAtMillis = 3))
        assertNull(store.artwork(second))
        val over = assertNotNull(EmbeddedArtwork.of(mime = "image/png", bytes = ByteArray(101) { 9 }))
        assertFalse(store.storeArtwork(over, assertNotNull(TrackID.of("art-d")), addedAtMillis = 4))
        assertContentEquals(larger.bytes, store.artwork(third)?.bytes)

        val flac = libraryFixture("embedded-art.flac")
        val cover = libraryFixture("cover.png").readBytes()
        val imported = store.import(listOf(
            ImportSource(relativePath = "Art/embedded-art.flac", modifiedAtMillis = 9, file = flac),
        ))
        val id = assertNotNull(imported.added.firstOrNull())
        assertContentEquals(cover, store.artwork(id)?.bytes)
        assertEquals("image/png", store.artwork(id)?.mime)
        assertNull(store.artwork(third))
        val stray = File(File(root, "art"), "not-a-track")
        stray.writeBytes(ByteArray(10) { 1 })
        store.close()
        val reopened = LibraryStore(root, files = POSIXFileStaging(root), mintID = ::mint, artworkBudget = budget)
        assertContentEquals(cover, reopened.artwork(id)?.bytes)
        assertFalse(stray.exists())
        assertTrue(artDirectoryBytes(root) <= budget.totalBytes)
        val track = assertNotNull(reopened.ownedTracks().firstOrNull { it.id == id })
        assertEquals("Art/embedded-art.flac", track.relativePath)
        assertEquals(AudioFormat.flac, track.format)
    }

    @Test fun testReopenClearsAPartialImportAndFinishesACommittedOne() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        val file = source("orbit.flac", file = "orbit.flac", modified = 7)
        assertFailsWith<Throwable> { store.importSources(listOf(file), crashAt = CrashPoint.afterPartial) }
        store.close()
        val cleared = LibraryStore(root)
        assertEquals(0, cleared.ownedTracks().size)
        val incoming = File(root, "incoming").list()!!.toList()
        assertTrue(incoming.isEmpty())
        assertFailsWith<Throwable> { cleared.importSources(listOf(file), crashAt = CrashPoint.afterInsert) }
        cleared.close()
        val recovered = LibraryStore(root)
        val tracks = recovered.ownedTracks()
        assertEquals(1, tracks.size)
        assertEquals("orbit.flac", tracks[0].relativePath)
        assertContentEquals(file.file.readBytes(), recovered.fileURL(tracks[0].id).readBytes())
        recovered.close()
        val again = LibraryStore(root)
        assertEquals(tracks.map { it.id }, again.ownedTracks().map { it.id })
        assertEquals(listOf("orbit.flac"), again.ownedTracks().map { it.relativePath })
    }

    /** `bookmark` is the persisted document address on Android, where the iPhone keeps a security-scoped bookmark. */
    @Test fun testLinkedFolderKeepsItsIDAndAsksToReconnect() {
        val root = Fixture.makeRoot()
        val store = LibraryStore(root)
        assertFailsWith<Throwable> { store.linkFolder(displayPath = " ", bookmark = "x".toByteArray()) }.let { error ->
            assertEquals(LinkError.Empty, error as? LinkError)
        }
        val linked = store.linkFolder(displayPath = "/Music/Night", bookmark = "bookmark-1".toByteArray())
        assertEquals(FolderLinkStatus.connected, linked.status)
        val again = store.linkFolder(displayPath = "/Music/Night", bookmark = "bookmark-2".toByteArray())
        assertEquals(linked.id, again.id)
        assertContentEquals("bookmark-2".toByteArray(), again.bookmark)
        assertEquals(1, store.linkedFolders().size)
        assertNull(store.reconnectNotice())
        val lost = store.applyProbe(id = linked.id, probe = null)
        assertEquals(FolderLinkStatus.needsReconnect, lost.folder.status)
        assertFalse(lost.refreshBookmark)
        assertEquals("Reconnect Night", store.reconnectNotice())
        assertEquals(linked.id, store.markNeedsReconnect(displayPath = "/Music/Night")?.id)
        val stale = store.applyProbe(id = linked.id, probe = LinkProbe(readable = true, stale = true))
        assertEquals(FolderLinkStatus.connected, stale.folder.status)
        assertTrue(stale.refreshBookmark)
        val restored = store.linkFolder(displayPath = "/Music/Night", bookmark = "bookmark-3".toByteArray())
        assertEquals(linked.id, restored.id)
        assertEquals(FolderLinkStatus.connected, restored.status)
        store.close()
        val reopened = LibraryStore(root)
        val folders = reopened.linkedFolders()
        assertEquals(listOf(linked.id), folders.map { it.id })
        assertEquals(listOf("bookmark-3".toByteArray().toList()), folders.map { it.bookmark.toList() })
        assertEquals(listOf(FolderLinkStatus.connected), folders.map { it.status })
    }

    /**
     * Adapted: only the half about naming a failed copy. `withScopedAccess`, which brackets work
     * with an iPhone security-scoped grant, has no meaning on Android and is not ported (see
     * Files.kt). A full disk is `noSpace()` here in place of `POSIXError(.ENOSPC)`; the error
     * Foundation gives as an NSError in the POSIX domain is the IOException the JVM gives, with
     * the system's text; and `POSIXError(.EIO)` is the JVM's IOException for EIO.
     */
    @Test fun testScopedAccessStopsOnlyAfterAGrant() {
        val failure = stagingFailure(filename = "orbit.flac", error = noSpace())
        val report = ImportReport(results = listOf(ImportItemResult.Added(TrackID.of("kept")!!), failure))
        assertEquals(listOf("kept"), report.added.map { it.rawValue })
        assertEquals(listOf("orbit.flac"), report.failures.map { it.filename })
        assertEquals(listOf(ImportFailureReason.noSpace), report.failures.map { it.reason })
        assertTrue(importNotice(report).contains("storage full for orbit.flac"))
        val full = IOException("No space left on device")
        assertEquals(ImportFailureReason.noSpace, importFailure(full))
        assertEquals(ImportFailureReason.unreadable, importFailure(IOException("Input/output error")))
    }

    @Test fun testSavedWheelAndLCDReloadAndOlderJSONKeepsTheDefaults() {
        val old = """{"shell":"smoke","haptics":false,"clicks":true}"""
        val decoded = storedJson.decodeFromString(PlayerSettings.serializer(), old)
        assertEquals(
            PlayerSettings(shell = ShellFinish.smoke, wheel = WheelTint.original, lcd = LCDAccent.blue, haptics = false, clicks = true),
            decoded,
        )

        val root = Fixture.makeRoot()
        val created = LibraryStore(root)
        created.close()
        val sql = SQL(File(root, "index.sqlite").path)
        sql.run(
            "INSERT INTO meta(key, value) VALUES('settings', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf(Bind.Text(old)),
        )
        sql.close()
        val reading = LibraryStore(root)
        val loaded = reading.loadSettings()
        reading.close()
        assertEquals(decoded, loaded)

        val store = LibraryStore(root)
        val saved = PlayerSettings(shell = ShellFinish.glacier, wheel = WheelTint.plum, lcd = LCDAccent.green, haptics = true, clicks = true)
        store.saveSettings(saved)
        store.close()
        val again = LibraryStore(root)
        assertEquals(saved, again.loadSettings())

        // The names the colors are saved under.
        val pink = PlayerSettings(shell = ShellFinish.rose, lcd = LCDAccent.pink, material = ShellMaterial.metal)
        again.saveSettings(pink)
        again.close()
        assertEquals(pink, LibraryStore(root).loadSettings())
        assertEquals(listOf("violet", "smoke", "glacier", "cobalt", "ember", "rose", "bone"), ShellFinish.entries.map { it.name })
        assertEquals(listOf("blue", "violet", "green", "pink"), LCDAccent.entries.map { it.name })
    }

    private fun mint(): TrackID = TrackID.of("id-${UUID.randomUUID().toString().lowercase()}")!!
}

private fun artDirectoryBytes(root: File): Long {
    val directory = File(root, "art")
    val names = directory.list()?.toList() ?: emptyList()
    return names.fold(0L) { sum, name ->
        val file = File(directory, name)
        sum + (if (file.isFile) file.length() else 0L)
    }
}

private fun libraryFixture(name: String): File = File(File(Fixture.root, "Native/OnePodCore/Tests/Fixtures"), name)

private fun source(path: String, file: String, modified: Long): ImportSource =
    ImportSource(
        relativePath = path,
        modifiedAtMillis = modified,
        file = File(Fixture.audio, file),
    )

/** Fails its `failAt`th write as a full disk does: `noSpace()` in place of `POSIXError(.ENOSPC)`. */
private class FailAfter(val base: POSIXFileStaging, val failAt: Int) : FileStaging {
    private var writes = 0

    override fun writePartial(from: File, name: String): Long {
        writes += 1
        if (writes == failAt) throw noSpace()
        return base.writePartial(from, name)
    }

    override fun promotePartial(name: String, to: String) {
        base.promotePartial(name, to)
    }

    override fun remove(relative: String) = base.remove(relative)
    override fun exists(relative: String): Boolean = base.exists(relative)
    override fun byteCount(relative: String): Long? = base.byteCount(relative)
}
