import XCTest
@testable import OnePodCore

final class LibraryStoreTests: XCTestCase {
    func testImportsRealMP3AndFLACAndKeepsBytesAcrossRestart() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let report = try store.import([
            source("Rips/glass.mp3", file: "glass.mp3", modified: 1000),
            source("Rips/orbit.flac", file: "orbit.flac", modified: 2000),
        ])
        XCTAssertEqual(report.added.count, 2)
        XCTAssertEqual(importNotice(report), "2 added")
        let tracks = try store.ownedTracks()
        XCTAssertEqual(Set(tracks.map(\.format)), [.mp3, .flac])
        XCTAssertEqual(tracks.map(\.title).sorted(), ["glass", "orbit"])
        XCTAssertTrue(tracks.allSatisfy { $0.collection == .owned && $0.available })
        XCTAssertFalse(tracks.contains { DemoCatalog.records.map(\.id).contains($0.id.rawValue) })
        for track in tracks {
            let stored = try Data(contentsOf: store.fileURL(for: track.id))
            let originalName = track.format == .mp3 ? "glass.mp3" : "orbit.flac"
            let original = try Data(contentsOf: Fixture.audio.appendingPathComponent(originalName))
            XCTAssertEqual(stored, original)
        }
        let ids = Set(tracks.map(\.id))
        try store.saveCheckpoint(PlaybackCheckpoint(collection: .owned, trackID: tracks[0].id, position: 4.5, wasPlaying: true))
        store.close()
        let reopened = try LibraryStore(root: root)
        XCTAssertEqual(Set(try reopened.ownedTracks().map(\.id)), ids)
        let checkpoint = try reopened.loadCheckpoint()
        XCTAssertEqual(checkpoint?.trackID, tracks[0].id)
        XCTAssertEqual(checkpoint?.position, 4.5)
        XCTAssertEqual(checkpoint?.wasPlaying, true)
        XCTAssertEqual(try reopened.loadCollection(), .owned)
        let demo = DemoCatalog.tracks(audioDirectory: Fixture.audio)
        XCTAssertEqual(demo.map(\.id.rawValue), ["orbit", "glass", "drift"])
        XCTAssertTrue(demo.allSatisfy { $0.collection == .demo && $0.available })
    }

    func testDuplicateImportReportsTheSameID() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("glass.mp3", file: "glass.mp3", modified: 50)
        let first = try store.import([file])
        let second = try store.import([file])
        XCTAssertEqual(first.added, second.duplicates)
        XCTAssertEqual(try store.ownedTracks().count, 1)
        // A new modification time on the same bytes is still the same file.
        let renamedTime = ImportSource(relativePath: "glass.mp3", modifiedAtMillis: 99, fileURL: file.fileURL)
        let third = try store.import([renamedTime])
        XCTAssertEqual(third.duplicates, first.added)
        // Another file at that path is another track.
        let replaced = ImportSource(relativePath: "glass.mp3", modifiedAtMillis: 120, fileURL: Fixture.audio.appendingPathComponent("orbit.flac"))
        let fourth = try store.import([replaced])
        XCTAssertEqual(fourth.added.count, 1)
        XCTAssertEqual(try store.ownedTracks().count, 2)
        XCTAssertNotEqual(fourth.added[0], first.added[0])
    }

    func testTheSameFileUnderAnotherPathIsAlreadyInTheLibrary() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        // A folder added from Nextcloud, then the folder above it: the same file, one level deeper.
        let first = try store.import([source("Rips/glass.mp3", file: "glass.mp3", modified: 10)])
        let second = try store.import([source("Music/Rips/glass.mp3", file: "glass.mp3", modified: 20)])
        XCTAssertEqual(second.duplicates, first.added)
        XCTAssertEqual(importNotice(second), "1 already in your collection")
        XCTAssertEqual(try store.ownedTracks().map(\.id), first.added)

        // A song from Nextcloud, and the same song kept from the music server, filed by its names.
        let shout = AudioTags(title: "Shout", artist: "Tears for Fears", album: "Songs from the Big Chair", disc: 1, trackNumber: 1)
        let flac = Fixture.audio.appendingPathComponent("orbit.flac")
        let cloud = try store.import([ImportSource(relativePath: "Big Chair/01 Shout.flac", modifiedAtMillis: 5, fileURL: flac, tags: shout)])
        XCTAssertEqual(cloud.added.count, 1)
        let kept = try store.import([ImportSource(relativePath: "Tears for Fears/Songs from the Big Chair/01 Shout.flac", modifiedAtMillis: 0, fileURL: flac, tags: shout)])
        XCTAssertEqual(kept.duplicates, cloud.added)
        // Other bytes with the same names are another file, and so are the same bytes named otherwise.
        let mp3 = Fixture.audio.appendingPathComponent("glass.mp3")
        XCTAssertEqual(try store.import([ImportSource(relativePath: "Big Chair/01 Shout.mp3", modifiedAtMillis: 5, fileURL: mp3, tags: shout)]).added.count, 1)
        var live = shout
        live.title = "Shout (Live)"
        XCTAssertEqual(try store.import([ImportSource(relativePath: "Live/01 Shout.flac", modifiedAtMillis: 5, fileURL: flac, tags: live)]).added.count, 1)
        XCTAssertEqual(try store.ownedTracks().count, 4)

        // When the library's own file is gone, the new one is not turned away.
        try FileManager.default.removeItem(at: store.fileURL(for: first.added[0]))
        let again = try store.import([source("Elsewhere/Rips/glass.mp3", file: "glass.mp3", modified: 30)])
        XCTAssertEqual(again.added.count, 1)
        XCTAssertEqual(try store.ownedTracks().filter { $0.title == "glass" && $0.available }.map(\.id), again.added)
    }

    func testAFileAlreadyInTheLibraryTakesTheCoverItCameWith() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let first = try XCTUnwrap(store.import([source("Rips/glass.mp3", file: "glass.mp3", modified: 10)]).added.first)
        XCTAssertEqual(try store.hasArtwork(first), false)
        // Picked again from the folder above, where a cover lies beside it.
        var tags = readTags(file: Fixture.audio.appendingPathComponent("glass.mp3"))
        tags.artwork = try XCTUnwrap(EmbeddedArtwork(mime: "", bytes: Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3])))
        let again = try store.import([ImportSource(relativePath: "Music/Rips/glass.mp3", modifiedAtMillis: 10, fileURL: Fixture.audio.appendingPathComponent("glass.mp3"), tags: tags)])
        XCTAssertEqual(again.duplicates, [first])
        XCTAssertEqual(try store.hasArtwork(first), true)
    }

    func testInterruptedImportRecoversOrDisappears() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("orbit.flac", file: "orbit.flac", modified: 7)
        XCTAssertThrowsError(try store.importSources([file], crashAt: .afterPartial)) { error in
            XCTAssertEqual(error as? LibraryError, .interrupted)
        }
        try store.recover()
        XCTAssertEqual(try store.ownedTracks().count, 0)
        let incoming = try FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent("incoming").path)
        XCTAssertTrue(incoming.isEmpty)

        XCTAssertThrowsError(try store.importSources([file], crashAt: .afterInsert)) { error in
            XCTAssertEqual(error as? LibraryError, .interrupted)
        }
        try store.recover()
        let tracks = try store.ownedTracks()
        XCTAssertEqual(tracks.count, 1)
        XCTAssertTrue(tracks[0].available)
        let stored = try Data(contentsOf: store.fileURL(for: tracks[0].id))
        XCTAssertEqual(stored, try Data(contentsOf: file.fileURL))
        try store.recover()
        XCTAssertEqual(try store.ownedTracks().map(\.id), tracks.map(\.id))

        let again = try store.import([file])
        XCTAssertEqual(again.duplicates, [tracks[0].id])
    }

    func testPromoteCrashStillFinishesOnRecover() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("glass.mp3", file: "glass.mp3", modified: 8)
        XCTAssertThrowsError(try store.importSources([file], crashAt: .afterPromote))
        try store.recover()
        let tracks = try store.ownedTracks()
        XCTAssertEqual(tracks.count, 1)
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: tracks[0].id)), try Data(contentsOf: file.fileURL))
    }

    func testStorageFullKeepsTheCommittedFileAndNamesTheFailure() throws {
        let root = try Fixture.makeRoot()
        let staging = FailAfter(base: POSIXFileStaging(root: root), failAt: 2)
        let store = try LibraryStore(root: root, files: staging, mintID: LibraryStoreTests.mint)
        let report = try store.import([
            source("glass.mp3", file: "glass.mp3", modified: 1),
            source("orbit.flac", file: "orbit.flac", modified: 2),
        ])
        XCTAssertEqual(report.added.count, 1)
        XCTAssertEqual(report.failures.map(\.filename), ["orbit.flac"])
        XCTAssertEqual(report.failures.map(\.reason), [.noSpace])
        XCTAssertTrue(importNotice(report).contains("storage full for orbit.flac"))
        let tracks = try store.ownedTracks()
        XCTAssertEqual(tracks.count, 1)
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: tracks[0].id)).count, 277985)
    }

    func testMissingOwnedFileKeepsTheIDButIsNotPlayable() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("glass.mp3", file: "glass.mp3", modified: 3)
        let id = try XCTUnwrap(store.import([file]).added.first)
        let url = try store.fileURL(for: id)
        try FileManager.default.removeItem(at: url)
        store.close()
        let reopened = try LibraryStore(root: root)
        let track = try XCTUnwrap(reopened.ownedTracks().first)
        XCTAssertEqual(track.id, id)
        XCTAssertFalse(track.available)
        XCTAssertThrowsError(try reopened.fileURL(for: id))
    }

    func testAnEmptyLibraryInMemoryStandsInForOneThatCannotOpen() throws {
        // Where the library's folder should be there is a file: the library on disk cannot open.
        let parent = try Fixture.makeRoot()
        let blocked = parent.appendingPathComponent("1Pod")
        try Data("not a folder".utf8).write(to: blocked)
        XCTAssertThrowsError(try LibraryStore(root: blocked))

        let spare = FileManager.default.temporaryDirectory.appendingPathComponent("1Pod-unopened", isDirectory: true)
        try? FileManager.default.removeItem(at: spare)
        let stand = LibraryStore.inMemory()
        XCTAssertEqual(try stand.ownedTracks(), [])
        XCTAssertNil(try stand.loadCheckpoint())
        XCTAssertEqual(try stand.loadSettings(), PlayerSettings())
        // What is set while the app runs is held, in memory only.
        var settings = PlayerSettings()
        settings.shuffle = .songs
        try stand.saveSettings(settings)
        XCTAssertEqual(try stand.loadSettings().shuffle, .songs)
        XCTAssertFalse(FileManager.default.fileExists(atPath: spare.path), "nothing is written to disk")
        XCTAssertEqual(try Data(contentsOf: blocked), Data("not a folder".utf8), "what stood in the way is left as it was")
        XCTAssertEqual(try LibraryStore.inMemory().ownedTracks(), [], "each is empty, whatever another held")
    }

    func testUnsupportedFileAndFolderListing() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let text = root.appendingPathComponent("notes.txt")
        try Data("nope".utf8).write(to: text)
        let report = try store.import([ImportSource(relativePath: "notes.txt", modifiedAtMillis: 1, fileURL: text)])
        XCTAssertEqual(report.failures.map(\.reason), [.unsupportedType])
        XCTAssertTrue(try store.ownedTracks().isEmpty)

        let folder = root.appendingPathComponent("Album", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data(contentsOf: Fixture.audio.appendingPathComponent("glass.mp3")).write(to: folder.appendingPathComponent("glass.mp3"))
        try Data("x".utf8).write(to: folder.appendingPathComponent(".hidden.mp3"))
        let link = folder.appendingPathComponent("linked.mp3")
        try FileManager.default.createSymbolicLink(at: link, withDestinationURL: folder.appendingPathComponent("glass.mp3"))
        let nested = folder.appendingPathComponent("nested", isDirectory: true)
        try FileManager.default.createDirectory(at: nested, withIntermediateDirectories: true)
        try Data(contentsOf: Fixture.audio.appendingPathComponent("orbit.flac")).write(to: nested.appendingPathComponent("orbit.flac"))
        let listed = audioFiles(in: folder).map { libraryRelativePath(root: folder, file: $0) }
        XCTAssertEqual(listed, ["Album/glass.mp3", "Album/nested/orbit.flac"])

        let staged = try stageCopy(of: folder.appendingPathComponent("glass.mp3"), into: root.appendingPathComponent("tmp"))
        XCTAssertEqual(try Data(contentsOf: staged), try Data(contentsOf: folder.appendingPathComponent("glass.mp3")))
        XCTAssertTrue(FileManager.default.fileExists(atPath: folder.appendingPathComponent("glass.mp3").path))
    }

    func testFolderListingDoesNotFollowADirectoryLinkOrDropLaterFolders() throws {
        let root = try Fixture.makeRoot()
        let outside = root.appendingPathComponent("Outside", isDirectory: true)
        try FileManager.default.createDirectory(at: outside, withIntermediateDirectories: true)
        try Data(contentsOf: Fixture.audio.appendingPathComponent("glass.mp3")).write(to: outside.appendingPathComponent("far.mp3"))

        let folder = root.appendingPathComponent("Album", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try FileManager.default.createSymbolicLink(at: folder.appendingPathComponent("away"), withDestinationURL: outside)
        for name in ["disc1", "disc2"] {
            let disc = folder.appendingPathComponent(name, isDirectory: true)
            try FileManager.default.createDirectory(at: disc, withIntermediateDirectories: true)
            try Data(contentsOf: Fixture.audio.appendingPathComponent("orbit.flac")).write(to: disc.appendingPathComponent("orbit.flac"))
        }
        let listed = audioFiles(in: folder).map { libraryRelativePath(root: folder, file: $0) }
        XCTAssertEqual(listed, ["Album/disc1/orbit.flac", "Album/disc2/orbit.flac"])
    }

    func testWebStorageKeysStayPut() throws {
        let source = try String(contentsOf: Fixture.root.appendingPathComponent("Source/player.js"))
        XCTAssertTrue(source.contains("indexedDB.open('newp3-files'"))
        XCTAssertTrue(source.contains("localStorage.getItem('newp3.'"))
        let project = try String(contentsOf: Fixture.root.appendingPathComponent("iOS/1Pod.xcodeproj/project.pbxproj"))
        XCTAssertTrue(project.contains("app.1pod.player"))
        let ios = Fixture.root.appendingPathComponent("iOS/1Pod")
        guard let enumerator = FileManager.default.enumerator(at: ios, includingPropertiesForKeys: nil) else {
            return XCTFail("missing iOS sources")
        }
        for case let url as URL in enumerator where url.pathExtension == "swift" {
            let text = try String(contentsOf: url)
            XCTAssertFalse(text.contains("WKWebView"), url.lastPathComponent)
            XCTAssertFalse(text.contains("import WebKit"), url.lastPathComponent)
        }
    }

    func testFixturesKeepOriginalBytesNamesAndFolderBrowsing() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let tagged = libraryFixture("tagged.mp3")
        let untagged = libraryFixture("untagged.mp3")
        let damaged = libraryFixture("damaged.mp3")
        let originals = try [tagged, untagged, damaged].map { try Data(contentsOf: $0) }
        let report = try store.import([
            ImportSource(relativePath: "Rips/tagged.mp3", modifiedAtMillis: 10, fileURL: tagged),
            ImportSource(relativePath: "Night/untagged.mp3", modifiedAtMillis: 11, fileURL: untagged),
            ImportSource(relativePath: "Bad/damaged.mp3", modifiedAtMillis: 12, fileURL: damaged),
        ])
        XCTAssertEqual(report.added.count, 3)
        XCTAssertEqual(try [tagged, untagged, damaged].map { try Data(contentsOf: $0) }, originals)
        let tracks = try store.ownedTracks()
        let byPath = Dictionary(uniqueKeysWithValues: tracks.map { ($0.relativePath, $0) })
        let taggedTrack = try XCTUnwrap(byPath["Rips/tagged.mp3"])
        XCTAssertEqual(taggedTrack.title, "Glass Hours")
        XCTAssertEqual(taggedTrack.artist, "Sora Vale")
        XCTAssertEqual(taggedTrack.album, "Crosslight")
        XCTAssertEqual(taggedTrack.disc, 1)
        XCTAssertEqual(taggedTrack.trackNumber, 4)
        XCTAssertEqual(taggedTrack.format, .mp3)
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: taggedTrack.id)), originals[0])
        let loose = try XCTUnwrap(byPath["Night/untagged.mp3"])
        XCTAssertEqual(loose.title, "untagged")
        XCTAssertEqual(loose.artist, "Unknown artist")
        XCTAssertEqual(loose.album, "Night")
        XCTAssertEqual(loose.folder, "Night")
        let broken = try XCTUnwrap(byPath["Bad/damaged.mp3"])
        XCTAssertEqual(broken.title, "damaged")
        XCTAssertEqual(broken.folder, "Bad")
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: broken.id)), originals[2])
        let folders = menuRows(page: .folders(index: 0), tracks: tracks, collection: .owned, settings: PlayerSettings())
        XCTAssertTrue(folders.contains { $0.action == .openFolder("Night") })
        let night = menuRows(page: .folder("Night", index: 0), tracks: tracks, collection: .owned, settings: PlayerSettings())
        XCTAssertEqual(night.map(\.title), ["untagged"])
        let tags = readTags(prefix: try Data(contentsOf: tagged))
        XCTAssertEqual(tags.title, "Glass Hours")
        XCTAssertNil(tags.artwork)
        XCTAssertNil(EmbeddedArtwork(mime: "image/png", bytes: Data(count: EmbeddedArtwork.maxBytes)))
        XCTAssertNil(EmbeddedArtwork(mime: "text/plain", bytes: Data([1, 2, 3])))
        XCTAssertNotNil(EmbeddedArtwork(mime: "image/png", bytes: Data(count: EmbeddedArtwork.maxBytes - 1)))
    }

    func testFLACArtAndMultiDiscOrder() throws {
        let cover = try Data(contentsOf: libraryFixture("cover.png"))
        let flac = try Data(contentsOf: libraryFixture("embedded-art.flac"))
        let tags = readTags(prefix: flac)
        XCTAssertEqual(tags.title, "Low Orbit")
        XCTAssertEqual(tags.artist, "Phase Index")
        XCTAssertEqual(tags.album, "Soft Relay")
        XCTAssertEqual(tags.artwork?.mime, "image/png")
        XCTAssertEqual(tags.artwork?.bytes, cover)
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let report = try store.import([
            ImportSource(relativePath: "Two Sides/disc1.mp3", modifiedAtMillis: 1, fileURL: libraryFixture("disc1.mp3")),
            ImportSource(relativePath: "Two Sides/disc2.mp3", modifiedAtMillis: 2, fileURL: libraryFixture("disc2.mp3")),
            ImportSource(relativePath: "Art/embedded-art.flac", modifiedAtMillis: 3, fileURL: libraryFixture("embedded-art.flac")),
        ])
        XCTAssertEqual(report.added.count, 3)
        let tracks = try store.ownedTracks()
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: tracks.first { $0.format == .flac }!.id)), flac)
        let album = try XCTUnwrap(groupAlbums(tracks).first { $0.title == "Two Sides" })
        XCTAssertEqual(album.tracks.map(\.title), ["Side A", "Side B"])
        XCTAssertEqual(album.tracks.map(\.disc), [1, 2])
        XCTAssertEqual(album.tracks.map(\.relativePath), ["Two Sides/disc1.mp3", "Two Sides/disc2.mp3"])
    }

    func testArtworkCacheKeepsThePictureAndDropsTheOldest() throws {
        let root = try Fixture.makeRoot()
        let budget = ArtworkBudget(totalBytes: 100)
        let store = try LibraryStore(root: root, files: POSIXFileStaging(root: root), mintID: LibraryStoreTests.mint, artworkBudget: budget)
        let small = try XCTUnwrap(EmbeddedArtwork(mime: "image/png", bytes: Data(repeating: 7, count: 60)))
        let first = try XCTUnwrap(TrackID(rawValue: "art-a"))
        let second = try XCTUnwrap(TrackID(rawValue: "art-b"))
        XCTAssertTrue(try store.storeArtwork(small, for: first, addedAtMillis: 1))
        XCTAssertTrue(try store.storeArtwork(small, for: second, addedAtMillis: 2))
        XCTAssertNil(try store.artwork(for: first))
        XCTAssertEqual(try store.artwork(for: second)?.bytes.count, 60)
        let larger = try XCTUnwrap(EmbeddedArtwork(mime: "image/png", bytes: Data(repeating: 8, count: 80)))
        let third = try XCTUnwrap(TrackID(rawValue: "art-c"))
        XCTAssertTrue(try store.storeArtwork(larger, for: third, addedAtMillis: 3))
        XCTAssertNil(try store.artwork(for: second))
        let over = try XCTUnwrap(EmbeddedArtwork(mime: "image/png", bytes: Data(repeating: 9, count: 101)))
        XCTAssertFalse(try store.storeArtwork(over, for: try XCTUnwrap(TrackID(rawValue: "art-d")), addedAtMillis: 4))
        XCTAssertEqual(try store.artwork(for: third)?.bytes, larger.bytes)

        let flac = libraryFixture("embedded-art.flac")
        let cover = try Data(contentsOf: libraryFixture("cover.png"))
        let imported = try store.import([
            ImportSource(relativePath: "Art/embedded-art.flac", modifiedAtMillis: 9, fileURL: flac),
        ])
        let id = try XCTUnwrap(imported.added.first)
        XCTAssertEqual(try store.artwork(for: id)?.bytes, cover)
        XCTAssertEqual(try store.artwork(for: id)?.mime, "image/png")
        XCTAssertNil(try store.artwork(for: third))
        let stray = root.appendingPathComponent("art", isDirectory: true).appendingPathComponent("not-a-track")
        try Data(repeating: 1, count: 10).write(to: stray)
        store.close()
        let reopened = try LibraryStore(root: root, files: POSIXFileStaging(root: root), mintID: LibraryStoreTests.mint, artworkBudget: budget)
        XCTAssertEqual(try reopened.artwork(for: id)?.bytes, cover)
        XCTAssertFalse(FileManager.default.fileExists(atPath: stray.path))
        XCTAssertLessThanOrEqual(artDirectoryBytes(root), budget.totalBytes)
        let track = try XCTUnwrap(reopened.ownedTracks().first { $0.id == id })
        XCTAssertEqual(track.relativePath, "Art/embedded-art.flac")
        XCTAssertEqual(track.format, .flac)
    }

    func testReopenClearsAPartialImportAndFinishesACommittedOne() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("orbit.flac", file: "orbit.flac", modified: 7)
        XCTAssertThrowsError(try store.importSources([file], crashAt: .afterPartial))
        store.close()
        let cleared = try LibraryStore(root: root)
        XCTAssertEqual(try cleared.ownedTracks().count, 0)
        let incoming = try FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent("incoming").path)
        XCTAssertTrue(incoming.isEmpty)
        XCTAssertThrowsError(try cleared.importSources([file], crashAt: .afterInsert))
        cleared.close()
        let recovered = try LibraryStore(root: root)
        let tracks = try recovered.ownedTracks()
        XCTAssertEqual(tracks.count, 1)
        XCTAssertEqual(tracks[0].relativePath, "orbit.flac")
        XCTAssertEqual(try Data(contentsOf: recovered.fileURL(for: tracks[0].id)), try Data(contentsOf: file.fileURL))
        recovered.close()
        let again = try LibraryStore(root: root)
        XCTAssertEqual(try again.ownedTracks().map(\.id), tracks.map(\.id))
        XCTAssertEqual(try again.ownedTracks().map(\.relativePath), ["orbit.flac"])
    }

    func testLinkedFolderKeepsItsIDAndAsksToReconnect() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        XCTAssertThrowsError(try store.linkFolder(displayPath: " ", bookmark: Data("x".utf8))) { error in
            XCTAssertEqual(error as? LinkError, .empty)
        }
        let linked = try store.linkFolder(displayPath: "/Music/Night", bookmark: Data("bookmark-1".utf8))
        XCTAssertEqual(linked.status, .connected)
        let again = try store.linkFolder(displayPath: "/Music/Night", bookmark: Data("bookmark-2".utf8))
        XCTAssertEqual(again.id, linked.id)
        XCTAssertEqual(again.bookmark, Data("bookmark-2".utf8))
        XCTAssertEqual(try store.linkedFolders().count, 1)
        XCTAssertNil(try store.reconnectNotice())
        let lost = try store.applyProbe(id: linked.id, probe: nil)
        XCTAssertEqual(lost.folder.status, .needsReconnect)
        XCTAssertFalse(lost.refreshBookmark)
        XCTAssertEqual(try store.reconnectNotice(), "Reconnect Night")
        XCTAssertEqual(try store.markNeedsReconnect(displayPath: "/Music/Night")?.id, linked.id)
        let stale = try store.applyProbe(id: linked.id, probe: LinkProbe(readable: true, stale: true))
        XCTAssertEqual(stale.folder.status, .connected)
        XCTAssertTrue(stale.refreshBookmark)
        let restored = try store.linkFolder(displayPath: "/Music/Night", bookmark: Data("bookmark-3".utf8))
        XCTAssertEqual(restored.id, linked.id)
        XCTAssertEqual(restored.status, .connected)
        store.close()
        let reopened = try LibraryStore(root: root)
        let folders = try reopened.linkedFolders()
        XCTAssertEqual(folders.map(\.id), [linked.id])
        XCTAssertEqual(folders.map(\.bookmark), [Data("bookmark-3".utf8)])
        XCTAssertEqual(folders.map(\.status), [.connected])
    }

    func testScopedAccessStopsOnlyAfterAGrant() throws {
        var calls: [String] = []
        let value = withScopedAccess(start: { calls.append("start"); return true }, stop: { calls.append("stop") }) {
            calls.append("body")
            return 1
        }
        XCTAssertEqual(value, 1)
        XCTAssertEqual(calls, ["start", "body", "stop"])
        calls.removeAll()
        let denied: Int? = withScopedAccess(start: { calls.append("start"); return false }, stop: { calls.append("stop") }) { 1 }
        XCTAssertNil(denied)
        XCTAssertEqual(calls, ["start"])
        calls.removeAll()
        XCTAssertThrowsError(try withScopedAccess(start: { calls.append("start"); return true }, stop: { calls.append("stop") }) { () -> Int in
            throw ImportFailureReason.unreadable
        })
        XCTAssertEqual(calls, ["start", "stop"])
        let failure = stagingFailure(filename: "orbit.flac", error: POSIXError(.ENOSPC))
        let report = ImportReport(results: [.added(TrackID(rawValue: "kept")!), failure])
        XCTAssertEqual(report.added.map(\.rawValue), ["kept"])
        XCTAssertEqual(report.failures.map(\.filename), ["orbit.flac"])
        XCTAssertEqual(report.failures.map(\.reason), [.noSpace])
        XCTAssertTrue(importNotice(report).contains("storage full for orbit.flac"))
        let full = NSError(domain: NSPOSIXErrorDomain, code: Int(POSIXError.ENOSPC.rawValue))
        XCTAssertEqual(importFailure(for: full), .noSpace)
        XCTAssertEqual(importFailure(for: POSIXError(.EIO)), .unreadable)
    }

    func testSavedWheelAndLCDReloadAndOlderJSONKeepsTheDefaults() throws {
        let old = Data(#"{"shell":"smoke","haptics":false,"clicks":true}"#.utf8)
        let decoded = try JSONDecoder().decode(PlayerSettings.self, from: old)
        XCTAssertEqual(
            decoded,
            PlayerSettings(shell: .smoke, wheel: .original, lcd: .blue, haptics: false, clicks: true)
        )

        let root = try Fixture.makeRoot()
        let created = try LibraryStore(root: root)
        created.close()
        let sql = try SQL(path: root.appendingPathComponent("index.sqlite").path)
        try sql.run(
            "INSERT INTO meta(key, value) VALUES('settings', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            [.text(String(decoding: old, as: UTF8.self))]
        )
        sql.close()
        let reading = try LibraryStore(root: root)
        let loaded = try reading.loadSettings()
        reading.close()
        XCTAssertEqual(loaded, decoded)

        let store = try LibraryStore(root: root)
        let saved = PlayerSettings(shell: .glacier, wheel: .plum, lcd: .green, haptics: true, clicks: true)
        try store.saveSettings(saved)
        store.close()
        let again = try LibraryStore(root: root)
        XCTAssertEqual(try again.loadSettings(), saved)

        // The names the colors are saved under.
        let pink = PlayerSettings(shell: .rose, lcd: .pink, material: .metal)
        try again.saveSettings(pink)
        again.close()
        XCTAssertEqual(try LibraryStore(root: root).loadSettings(), pink)
        XCTAssertEqual(ShellFinish.allCases.map(\.rawValue), ["violet", "smoke", "glacier", "cobalt", "ember", "rose", "bone"])
        XCTAssertEqual(LCDAccent.allCases.map(\.rawValue), ["blue", "violet", "green", "pink"])
    }

    private static func mint() -> TrackID {
        TrackID(rawValue: "id-\(UUID().uuidString.lowercased())")!
    }
}

private func artDirectoryBytes(_ root: URL) -> Int64 {
    let directory = root.appendingPathComponent("art", isDirectory: true)
    let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
    return names.reduce(0) { sum, name in
        let size = (try? directory.appendingPathComponent(name).resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
        return sum + Int64(size)
    }
}

private func libraryFixture(_ name: String) -> URL {
    var url = URL(fileURLWithPath: #filePath)
    url.deleteLastPathComponent()
    url.deleteLastPathComponent()
    return url.appendingPathComponent("Fixtures").appendingPathComponent(name)
}

private func source(_ path: String, file: String, modified: Int64) -> ImportSource {
    ImportSource(
        relativePath: path,
        modifiedAtMillis: modified,
        fileURL: Fixture.audio.appendingPathComponent(file)
    )
}

private final class FailAfter: FileStaging {
    let base: POSIXFileStaging
    let failAt: Int
    private var writes = 0

    init(base: POSIXFileStaging, failAt: Int) {
        self.base = base
        self.failAt = failAt
    }

    func writePartial(from source: URL, name: String) throws -> Int64 {
        writes += 1
        if writes == failAt { throw POSIXError(.ENOSPC) }
        return try base.writePartial(from: source, name: name)
    }

    func promotePartial(name: String, to finalName: String) throws {
        try base.promotePartial(name: name, to: finalName)
    }

    func remove(_ relative: String) throws { try base.remove(relative) }
    func exists(_ relative: String) -> Bool { base.exists(relative) }
    func byteCount(_ relative: String) -> Int64? { base.byteCount(relative) }
}
