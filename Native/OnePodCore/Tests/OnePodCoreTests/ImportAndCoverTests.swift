import Foundation
import ImageIO
import XCTest
@testable import OnePodCore

final class ImportAndCoverTests: XCTestCase {
    // MARK: Large imports

    func testCopyingABigFileDoesNotHoldItInMemory() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let big = root.appendingPathComponent("big.flac")
        let megabytes = 96
        try writeFile(big, megabytes: megabytes)
        let before = memoryFootprint()
        let copy = try stageCopy(of: big, into: root.appendingPathComponent("scratch"))
        let grown = memoryFootprint() - before
        XCTAssertEqual(try copy.resourceValues(forKeys: [.fileSizeKey]).fileSize, megabytes * 1024 * 1024)
        // The copy moves a megabyte at a time. Ten files of a hundred megabytes used to sit in
        // memory together, twice over, which is what stopped the app.
        XCTAssertLessThan(grown, 24 * 1024 * 1024, "the copy kept \(grown / 1_048_576) MB alive")
    }

    func testAStagedCopyIsTakenNotCopiedAgain() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(root: root.appendingPathComponent("library"))
        let original = root.appendingPathComponent("picked.flac")
        let bytes = flac(title: "Moved", artist: "Mover", album: "Moving")
        try bytes.write(to: original)
        let scratch = root.appendingPathComponent("scratch")
        let staged = try stageCopy(of: original, into: scratch)
        let report = try store.import([ImportSource(relativePath: "Moving/picked.flac", modifiedAtMillis: 5, fileURL: staged, staged: true)])
        let id = try XCTUnwrap(report.added.first)
        XCTAssertFalse(FileManager.default.fileExists(atPath: staged.path), "the staged copy was moved into the library")
        XCTAssertTrue(FileManager.default.fileExists(atPath: original.path), "the listener's own file is untouched")
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: id)), bytes)
        // The tags were read before the file moved.
        XCTAssertEqual(try store.ownedTracks().map(\.title), ["Moved"])
        XCTAssertEqual(try store.ownedTracks().map(\.artist), ["Mover"])
        let incoming = root.appendingPathComponent("library/incoming")
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: incoming.path), [])

        // The same file again is known before anything is copied.
        XCTAssertEqual(try store.imported(relativePath: "Moving/picked.flac", byteLength: Int64(bytes.count), modifiedAtMillis: 5), id)
        XCTAssertNil(try store.imported(relativePath: "Moving/picked.flac", byteLength: Int64(bytes.count), modifiedAtMillis: 6))
        XCTAssertNil(try store.imported(relativePath: "Other/picked.flac", byteLength: Int64(bytes.count), modifiedAtMillis: 5))
        // Handed in anyway, it is a duplicate, and the copy is left for whoever made it to remove.
        let again = try stageCopy(of: original, into: scratch)
        let second = try store.import([ImportSource(relativePath: "Moving/picked.flac", modifiedAtMillis: 5, fileURL: again, staged: true)])
        XCTAssertEqual(second.duplicates, [id])
        XCTAssertTrue(FileManager.default.fileExists(atPath: again.path))
        XCTAssertEqual(try store.ownedTracks().count, 1)
    }

    func testAnImportEndingLeavesTheCopiesOfAnotherStillAtWork() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let original = root.appendingPathComponent("picked.flac")
        try flac(title: "Shared").write(to: original)
        let scratch = root.appendingPathComponent("scratch")
        // An album being kept from the music server, and a selection from Files, at the same time.
        let keeping = newScratchFolder(within: scratch)
        let adding = newScratchFolder(within: scratch)
        XCTAssertNotEqual(keeping, adding)
        XCTAssertEqual(keeping.deletingLastPathComponent().standardizedFileURL.path, scratch.standardizedFileURL.path)
        let kept = try stageCopy(of: original, into: keeping)
        let added = try stageCopy(of: original, into: adding)
        // The selection is in, and its scratch folder goes. The song being kept is still waiting for the library.
        try FileManager.default.removeItem(at: adding)
        XCTAssertFalse(FileManager.default.fileExists(atPath: added.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: kept.path), "another import's copy was removed under it")
        // At launch nothing is at work, and the whole scratch folder goes.
        try FileManager.default.removeItem(at: scratch)
        XCTAssertFalse(FileManager.default.fileExists(atPath: kept.path))
    }

    func testAnInterruptedStagedImportIsClearedOrFinishedOnReopen() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let library = root.appendingPathComponent("library")
        let bytes = flac(title: "Halfway")
        let original = root.appendingPathComponent("half.flac")
        try bytes.write(to: original)
        func staged() throws -> ImportSource {
            ImportSource(
                relativePath: "half.flac", modifiedAtMillis: 1,
                fileURL: try stageCopy(of: original, into: root.appendingPathComponent("scratch")), staged: true
            )
        }
        let store = try LibraryStore(root: library)
        XCTAssertThrowsError(try store.importSources([try staged()], crashAt: .afterPartial))
        store.close()
        let cleared = try LibraryStore(root: library)
        XCTAssertEqual(try cleared.ownedTracks().count, 0)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: library.appendingPathComponent("incoming").path), [])
        XCTAssertThrowsError(try cleared.importSources([try staged()], crashAt: .afterInsert))
        cleared.close()
        let finished = try LibraryStore(root: library)
        let tracks = try finished.ownedTracks()
        XCTAssertEqual(tracks.map(\.title), ["Halfway"])
        XCTAssertEqual(try Data(contentsOf: finished.fileURL(for: try XCTUnwrap(tracks.first).id)), bytes)
    }

    func testTagsHandedInWithAFileAreTheOnesKept() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(root: root.appendingPathComponent("library"))
        let file = root.appendingPathComponent("song.flac")
        try flac(title: "In The File").write(to: file)
        let picture = try jpeg(side: 80)
        let given = AudioTags(title: "Handed In", artist: "Reader", album: "Folder Art", artwork: EmbeddedArtwork(mime: "image/jpeg", bytes: picture))
        let report = try store.import([ImportSource(relativePath: "song.flac", modifiedAtMillis: 1, fileURL: file, tags: given)])
        let id = try XCTUnwrap(report.added.first)
        XCTAssertEqual(try store.ownedTracks().first?.title, "Handed In")
        XCTAssertEqual(try store.artwork(for: id)?.bytes, picture)
    }

    func testAPickedFolderListsItsSongsAndFindsItsCover() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let folder = root.appendingPathComponent("Big Chair", isDirectory: true)
        let second = folder.appendingPathComponent("Disc 2", isDirectory: true)
        try FileManager.default.createDirectory(at: second, withIntermediateDirectories: true)
        let song = flac(title: "Shout")
        for name in ["01.flac", "02.flac", "Disc 2/03.flac"] { try song.write(to: folder.appendingPathComponent(name)) }
        try Data("words".utf8).write(to: folder.appendingPathComponent("notes.txt"))
        try jpeg(side: 16).write(to: folder.appendingPathComponent("Folder.JPG"))
        try jpeg(side: 16).write(to: folder.appendingPathComponent("back.jpg"))

        let picked = try XCTUnwrap(pickedFiles(at: folder))
        XCTAssertTrue(picked.isFolder)
        XCTAssertEqual(picked.files.map(\.relativePath), ["Big Chair/01.flac", "Big Chair/02.flac", "Big Chair/Disc 2/03.flac"])
        XCTAssertEqual(picked.files.map(\.byteLength), [Int64](repeating: Int64(song.count), count: 3))
        XCTAssertTrue(picked.files.allSatisfy { $0.modifiedAtMillis > 0 })
        XCTAssertEqual(folderCover(in: folder)?.lastPathComponent, "Folder.JPG")
        XCTAssertNil(folderCover(in: second), "a folder with no picture has no cover")

        let one = try XCTUnwrap(pickedFiles(at: folder.appendingPathComponent("01.flac")))
        XCTAssertFalse(one.isFolder)
        XCTAssertEqual(one.files.map(\.relativePath), ["01.flac"])
        XCTAssertNil(pickedFiles(at: folder.appendingPathComponent("gone.flac")))

        // One picture under any name is the cover. Two with no telling name are not.
        try jpeg(side: 16).write(to: second.appendingPathComponent("scan0001.png"))
        XCTAssertEqual(folderCover(in: second)?.lastPathComponent, "scan0001.png")
        try jpeg(side: 16).write(to: second.appendingPathComponent("scan0002.png"))
        XCTAssertNil(folderCover(in: second))
        XCTAssertNil(folderCover(in: folder.appendingPathComponent("nowhere")))

        // The cover is read as a picture, whatever its name claims.
        XCTAssertEqual(folderArtwork(in: folder)?.mime, "image/jpeg")
        XCTAssertNil(folderArtwork(in: second))
        let fake = root.appendingPathComponent("Fake", isDirectory: true)
        try FileManager.default.createDirectory(at: fake, withIntermediateDirectories: true)
        try Data("not a picture".utf8).write(to: fake.appendingPathComponent("cover.jpg"))
        XCTAssertNotNil(folderCover(in: fake))
        XCTAssertNil(folderArtwork(in: fake))
    }

    // MARK: Covers

    func testEverySongKeepsItsCoverInALibraryOfOrdinarySize() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(root: root)
        let cover = try jpeg(side: 1400)
        XCTAssertGreaterThan(cover.count, 150_000)
        var sources: [ImportSource] = []
        for index in 0..<60 {
            let file = root.appendingPathComponent("in-\(index).flac")
            try flac(title: "Song \(index)", pictures: [(3, "image/jpeg", cover)]).write(to: file)
            sources.append(ImportSource(relativePath: "Album/\(index).flac", modifiedAtMillis: Int64(index), fileURL: file))
        }
        let report = try store.import(sources)
        XCTAssertEqual(report.added.count, 60)
        let kept = try report.added.filter { try store.artwork(for: $0) != nil }
        XCTAssertEqual(kept.count, 60, "\(60 - kept.count) songs lost their cover")
    }

    func testACoverIsKnownByItsBytesNotItsLabel() throws {
        let picture = try jpeg(side: 64)
        // "image/jpg" is not a registered type, and a great many taggers write it.
        let mislabeled = readTags(prefix: id3(title: "Fallin'", pictures: [(3, "image/jpg", picture)]))
        XCTAssertEqual(mislabeled.title, "Fallin'")
        XCTAssertEqual(mislabeled.artwork?.mime, "image/jpeg")
        XCTAssertEqual(mislabeled.artwork?.bytes, picture)
        let unlabeled = readTags(prefix: id3(title: "Shout", pictures: [(3, "", picture)]))
        XCTAssertEqual(unlabeled.artwork?.bytes, picture)
        // Something that is not a picture and does not claim to be one is still refused.
        XCTAssertNil(readTags(prefix: id3(title: "Text", pictures: [(3, "text/plain", Data("not a picture".utf8))])).artwork)
    }

    func testTheFrontCoverIsChosenOverOtherPictures() throws {
        let back = try jpeg(side: 32)
        let front = try jpeg(side: 48)
        XCTAssertNotEqual(back, front)
        let disc = readTags(prefix: flac(title: "A", pictures: [(4, "image/jpeg", back), (3, "image/jpeg", front), (8, "image/jpeg", back)]))
        XCTAssertEqual(disc.artwork?.bytes, front)
        XCTAssertEqual(readTags(prefix: id3(title: "A", pictures: [(0, "image/jpeg", back), (3, "image/jpeg", front)])).artwork?.bytes, front)
        XCTAssertEqual(readTags(prefix: id3(title: "A", pictures: [(3, "image/jpeg", front), (4, "image/jpeg", back)])).artwork?.bytes, front)
        // With no front cover, the first picture is the one.
        XCTAssertEqual(readTags(prefix: id3(title: "A", pictures: [(4, "image/jpeg", back), (6, "image/jpeg", front)])).artwork?.bytes, back)
    }

    func testTagsAreReadHoweverFarIntoTheFileTheyReach() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        // A five-megabyte cover written ahead of the names, as some taggers do.
        let cover = try jpeg(side: 64) + Data(repeating: 0, count: 5 * 1024 * 1024)
        let disc = flac(title: "Far In", artist: "Deep", pictures: [(3, "image/jpeg", cover)], picturesFirst: true, padding: 8192)
        XCTAssertNil(readTags(prefix: disc).title, "four megabytes of prefix stop short of the names")
        let file = root.appendingPathComponent("far.flac")
        try disc.write(to: file)
        let tags = readTags(file: file)
        XCTAssertEqual(tags.title, "Far In")
        XCTAssertEqual(tags.artist, "Deep")
        XCTAssertEqual(tags.artwork?.bytes, cover)

        let tagged = root.appendingPathComponent("far.mp3")
        try id3(title: "Long Tag", pictures: [(3, "image/jpeg", cover)]).write(to: tagged)
        XCTAssertEqual(readTags(file: tagged).title, "Long Tag")
        XCTAssertEqual(readTags(file: tagged).artwork?.bytes, cover)

        // Small files read the same either way.
        let small = root.appendingPathComponent("small.flac")
        try flac(title: "Near").write(to: small)
        XCTAssertEqual(readTags(file: small), readTags(prefix: try Data(contentsOf: small)))
        // Nothing to read is no tags, not a fault.
        let empty = root.appendingPathComponent("empty.flac")
        try Data().write(to: empty)
        XCTAssertEqual(readTags(file: empty), AudioTags())
        XCTAssertEqual(readTags(file: root.appendingPathComponent("missing.flac")), AudioTags())
        try Data("fLaC".utf8).write(to: empty)
        XCTAssertEqual(readTags(file: empty), AudioTags())
        try (Data("ID3".utf8) + Data([3, 0, 0, 0x7F, 0x7F, 0x7F, 0x7F])).write(to: empty)
        XCTAssertEqual(readTags(file: empty), AudioTags())
    }

    func testTheOlderTagLayoutIsRead() throws {
        let picture = try jpeg(side: 40)
        func frame(_ id: String, _ body: Data) -> Data {
            Data(id.utf8) + Data([UInt8(body.count >> 16 & 0xFF), UInt8(body.count >> 8 & 0xFF), UInt8(body.count & 0xFF)]) + body
        }
        func text(_ id: String, _ value: String) -> Data { frame(id, Data([0]) + Data(value.utf8)) }
        var frames = text("TT2", "Everybody Wants to Rule the World") + text("TP1", "Tears for Fears")
        frames += text("TAL", "Songs from the Big Chair") + text("TRK", "3/8") + text("TPA", "1/1")
        frames += frame("PIC", Data([0]) + Data("JPG".utf8) + Data([3, 0]) + picture)
        let size = frames.count
        let header = Data("ID3".utf8) + Data([2, 0, 0, UInt8(size >> 21 & 0x7F), UInt8(size >> 14 & 0x7F), UInt8(size >> 7 & 0x7F), UInt8(size & 0x7F)])
        let tags = readTags(prefix: header + frames + Data([0xFF, 0xFB]))
        XCTAssertEqual(tags.title, "Everybody Wants to Rule the World")
        XCTAssertEqual(tags.artist, "Tears for Fears")
        XCTAssertEqual(tags.album, "Songs from the Big Chair")
        XCTAssertEqual(tags.trackNumber, 3)
        XCTAssertEqual(tags.disc, 1)
        XCTAssertEqual(tags.artwork?.mime, "image/jpeg")
        XCTAssertEqual(tags.artwork?.bytes, picture)
        // Cut short, it gives what it has and stops.
        for cut in [10, 11, 17, 40, header.count + frames.count - 1] {
            _ = readTags(prefix: (header + frames).prefix(cut))
        }
    }

    func testCoversAreKeptAtTheSizeTheScreenShowsThem() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(root: root)
        let large = try jpeg(side: 1400)
        let file = root.appendingPathComponent("large.flac")
        try flac(title: "Large", pictures: [(3, "image/jpeg", large)]).write(to: file)
        let id = try XCTUnwrap(try store.import([ImportSource(relativePath: "large.flac", modifiedAtMillis: 1, fileURL: file)]).added.first)
        let kept = try XCTUnwrap(try store.artwork(for: id))
        let size = try XCTUnwrap(pixelSize(kept.bytes))
        XCTAssertEqual(max(size.width, size.height), 600)
        XCTAssertLessThan(kept.bytes.count, large.count / 2)
        XCTAssertEqual(kept.mime, "image/jpeg")
        // A small picture is not touched, and neither is something that is not a picture.
        let small = try XCTUnwrap(EmbeddedArtwork(mime: "image/jpeg", bytes: try jpeg(side: 300)))
        XCTAssertEqual(shrunkCover(small), small)
        let odd = try XCTUnwrap(EmbeddedArtwork(mime: "image/png", bytes: Data(repeating: 7, count: 500_000)))
        XCTAssertEqual(shrunkCover(odd), odd)
        // The song's own file still holds the original.
        XCTAssertEqual(readTags(file: try store.fileURL(for: id)).artwork?.bytes, large)
    }

    func testCoversAnOlderLibraryLostAreFoundAgainWithoutSlowingTheOpen() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let picture = try jpeg(side: 90)
        var sources: [ImportSource] = []
        for (index, name) in ["dropped", "refused", "bare"].enumerated() {
            let file = root.appendingPathComponent("\(name).flac")
            try flac(title: name, pictures: name == "bare" ? [] : [(3, "image/jpeg", picture)]).write(to: file)
            sources.append(ImportSource(relativePath: "\(name).flac", modifiedAtMillis: Int64(index), fileURL: file))
        }
        let library = root.appendingPathComponent("library")
        let store = try LibraryStore(root: library)
        let ids = try store.import(sources).added
        XCTAssertEqual(ids.count, 3)
        XCTAssertTrue(try store.artworkBacklog().isEmpty)
        store.close()

        // Put it in the state the first version left a library in: one cover pushed out to make
        // room, one ruled out by the reader, and no mark that the files were looked at again.
        let index = try SQL(path: library.appendingPathComponent("index.sqlite").path)
        try index.run("DELETE FROM artwork WHERE track_id = ?", [.text(ids[0].rawValue)])
        try FileManager.default.removeItem(at: library.appendingPathComponent("art").appendingPathComponent(ids[0].rawValue))
        try index.run("UPDATE artwork SET mime = 'none', byte_length = 0 WHERE track_id = ?", [.text(ids[1].rawValue)])
        try index.run("DELETE FROM meta WHERE key = 'art_reader'")
        index.close()

        let reopened = try LibraryStore(root: library)
        // Opening does not read the files. It lists them for the app to read in the background.
        XCTAssertNil(try reopened.artwork(for: ids[0]))
        XCTAssertNil(try reopened.artwork(for: ids[1]))
        let backlog = try reopened.artworkBacklog()
        XCTAssertEqual(Set(backlog.map(\.id)), Set(ids))
        for item in backlog {
            try reopened.settleArtwork(readTags(file: item.file).artwork, for: item.id)
        }
        XCTAssertEqual(try reopened.artwork(for: ids[0])?.bytes, picture)
        XCTAssertEqual(try reopened.artwork(for: ids[1])?.bytes, picture)
        XCTAssertNil(try reopened.artwork(for: ids[2]))
        XCTAssertTrue(try reopened.artworkBacklog().isEmpty)
        // A track that is not in the library is not given a cover.
        try reopened.settleArtwork(EmbeddedArtwork(mime: "image/jpeg", bytes: picture), for: try XCTUnwrap(TrackID(rawValue: "stranger")))
        XCTAssertNil(try reopened.artwork(for: try XCTUnwrap(TrackID(rawValue: "stranger"))))
        reopened.close()
        // The second look happens once.
        let third = try LibraryStore(root: library)
        XCTAssertTrue(try third.artworkBacklog().isEmpty)
        XCTAssertEqual(try third.artwork(for: ids[1])?.bytes, picture)
    }

    func testCoverSearchFallsBackToThePlainTitleAndTheFirstArtist() throws {
        XCTAssertEqual(plainAlbumTitle("Songs From The Big Chair (Deluxe Edition)"), "Songs From The Big Chair")
        XCTAssertEqual(plainAlbumTitle("The Hurting [2013 Remaster]"), "The Hurting")
        XCTAssertEqual(plainAlbumTitle("As I Am (Expanded Edition) [Explicit]"), "As I Am")
        XCTAssertEqual(plainAlbumTitle("Girl on Fire (Remixes) - EP"), "Girl on Fire (Remixes)")
        XCTAssertEqual(plainAlbumTitle("The Wall (Disc 2)"), "The Wall")
        XCTAssertEqual(plainAlbumTitle("The Wall [CD1]"), "The Wall")
        XCTAssertEqual(plainAlbumTitle("Abbey Road - Remastered"), "Abbey Road")
        // What is part of the name stays.
        for title in ["Tears Roll Down (Greatest Hits 82-92)", "Unplugged (Live)", "(What's the Story) Morning Glory?", "EP", "(Deluxe)", "The Singles Collection", "Mezzanine"] {
            XCTAssertEqual(plainAlbumTitle(title), title)
        }
        XCTAssertEqual(plainAlbumTitle("  "), "")

        XCTAssertEqual(leadArtist("Alicia Keys feat. Jay-Z"), "Alicia Keys")
        XCTAssertEqual(leadArtist("JAY-Z Featuring Alicia Keys"), "JAY-Z")
        XCTAssertEqual(leadArtist("Alicia Keys; Maxwell"), "Alicia Keys")
        XCTAssertEqual(leadArtist("Alicia Keys (feat. Miguel)"), "Alicia Keys")
        for name in ["Tears for Fears", "Simon & Garfunkel", "AC/DC", "Earth, Wind & Fire", "feat. Nobody", ""] {
            XCTAssertEqual(leadArtist(name), name)
        }

        func queries(_ artist: String, _ album: String) -> [String] {
            coverLookupURLs(artist: artist, album: album).compactMap {
                URLComponents(url: $0, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "query" }?.value
            }
        }
        XCTAssertEqual(queries("Alicia Keys feat. Nicki Minaj", "Girl On Fire (Deluxe Version)"), [
            "releasegroup:\"Girl On Fire (Deluxe Version)\" AND artist:\"Alicia Keys feat. Nicki Minaj\"",
            "releasegroup:\"Girl On Fire (Deluxe Version)\" AND artist:\"Alicia Keys\"",
            "releasegroup:\"Girl On Fire\" AND artist:\"Alicia Keys feat. Nicki Minaj\"",
            "releasegroup:\"Girl On Fire\" AND artist:\"Alicia Keys\"",
            "release:\"Girl On Fire\" AND artist:\"Alicia Keys\"",
            "releasegroup:(girl AND on AND fire) AND artist:\"Alicia Keys\"",
            "releasegroup:\"Girl On Fire\" AND artist:\"Various Artists\"",
        ])
        // A plain title and a plain name are asked for once as written, then among releases, as
        // loose words, and as a collection.
        XCTAssertEqual(queries("Tears for Fears", "The Hurting"), [
            "releasegroup:\"The Hurting\" AND artist:\"Tears for Fears\"",
            "release:\"The Hurting\" AND artist:\"Tears for Fears\"",
            "releasegroup:(the AND hurting) AND artist:\"Tears for Fears\"",
            "releasegroup:\"The Hurting\" AND artist:\"Various Artists\"",
        ])
        // A span of years is punctuated differently there, so the loose form leaves it out.
        XCTAssertTrue(queries("Tears for Fears", "Tears Roll Down (Greatest Hits 82-92)").contains(
            "releasegroup:(tears AND roll AND down AND greatest AND hits) AND artist:\"Tears for Fears\""))
        // One word is too little for the loose form, and for a collection by anyone.
        XCTAssertEqual(queries("Alicia Keys", "HERE"), ["releasegroup:\"HERE\" AND artist:\"Alicia Keys\"", "release:\"HERE\" AND artist:\"Alicia Keys\""])
        XCTAssertFalse(queries("The Beatles", "1962-1966").contains { $0.contains("releasegroup:(") })
        XCTAssertTrue(coverLookupURLs(artist: "Anyone", album: " ").isEmpty)
        XCTAssertTrue(coverLookupURLs(artist: "A feat. B", album: "C (Deluxe)").allSatisfy { $0.host == "musicbrainz.org" && $0.scheme == "https" })

        let reply = Data(#"{"release-groups":[{"id":"single","score":100,"primary-type":"Single"},{"id":"weak","score":60,"primary-type":"Album"},{"id":"album","score":95,"primary-type":"Album"},{"id":"untyped","score":91}]}"#.utf8)
        XCTAssertEqual(parseReleaseGroupIDs(reply), ["album", "single", "untyped"])
        XCTAssertEqual(parseReleaseGroupIDs(Data("oops".utf8)), [])
        XCTAssertEqual(parseReleaseGroupIDs(Data(#"{"release-groups":[]}"#.utf8)), [])
    }

    // MARK: A line too long for the screen

    func testALongLineWaitsThenSlidesRoundToWhereItBegan() {
        let line = Marquee(text: 300, box: 180, gap: 40, speed: 30, hold: 1, ramp: 0.35)
        XCTAssertTrue(line.overflows)
        XCTAssertEqual(line.lap, 340)
        // It stands still for the first second.
        XCTAssertEqual(line.offset(at: 0), 0)
        XCTAssertEqual(line.offset(at: 0.99), 0)
        XCTAssertGreaterThan(line.offset(at: 1.3), 0)
        // Then it moves one way, without a jump, and no faster than its pace.
        let travel = 340.0 / 30 + 0.35
        var last = 0.0
        var time = 1.0
        while time < 1 + travel {
            let now = line.offset(at: time)
            XCTAssertGreaterThanOrEqual(now, last - 1e-9, "went backwards at \(time)")
            XCTAssertLessThanOrEqual(now - last, 30.0 / 60 + 1e-6, "jumped at \(time)")
            last = now
            time += 1.0 / 60
        }
        // One lap puts the second copy of the line exactly where the first one was.
        XCTAssertEqual(line.offset(at: 1 + travel - 1e-6), 340, accuracy: 0.001)
        // Then it waits again, and goes again.
        XCTAssertEqual(line.offset(at: 1 + travel + 0.5), 0)
        XCTAssertGreaterThan(line.offset(at: 2 * (1 + travel) - 2), 0)

        // A line that fits never moves.
        let short = Marquee(text: 100, box: 180, gap: 40, speed: 30)
        XCTAssertFalse(short.overflows)
        XCTAssertEqual(short.offset(at: 5), 0)
        XCTAssertFalse(Marquee(text: 180.2, box: 180, gap: 40, speed: 30).overflows)
        // Nonsense in is a line standing still, not a fault.
        XCTAssertEqual(Marquee(text: .nan, box: 180, gap: 40, speed: 30).offset(at: 5), 0)
        XCTAssertEqual(Marquee(text: 300, box: 0, gap: 40, speed: 30).offset(at: 5), 0)
        XCTAssertEqual(Marquee(text: 300, box: 180, gap: 40, speed: 0).offset(at: 5), 0)
        XCTAssertEqual(line.offset(at: -3), 0)
        XCTAssertEqual(line.offset(at: .infinity), 0)
        XCTAssertEqual(Marquee(text: 300, box: 180, gap: -9, speed: 30, hold: -1, ramp: -1).offset(at: 1), 30, accuracy: 0.001)
    }

    // MARK: Playlists

    func testUnplayedIsEverySongNotHeardYet() throws {
        let tracks = (0..<120).map { sampleTrack(id: "t\($0)", title: "Song \($0)") }
        var history: PlayHistory = [:]
        XCTAssertEqual(smartPlaylist(.unplayed, tracks: tracks, history: history, day: 20_000).count, 120)
        recordPlay(&history, track: tracks[100].id, atMillis: 1)
        let left = smartPlaylist(.unplayed, tracks: tracks, history: history, day: 20_000)
        XCTAssertEqual(left.count, 119)
        XCTAssertFalse(left.contains { $0.id == tracks[100].id })
        // The lists that are a "top" or a "latest" stay short.
        XCTAssertEqual(smartPlaylist(.recentlyAdded, tracks: tracks, history: history, day: 20_000).count, 50)
        XCTAssertEqual(smartPlaylist(.todaysMix, tracks: tracks, history: history, day: 20_000).count, 25)
    }
}

// MARK: Fixtures built in memory

func memoryFootprint() -> Int64 {
    var info = task_vm_info_data_t()
    var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
    let result = withUnsafeMutablePointer(to: &info) {
        $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
            task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
        }
    }
    return result == KERN_SUCCESS ? Int64(info.phys_footprint) : 0
}

func writeFile(_ url: URL, megabytes: Int) throws {
    FileManager.default.createFile(atPath: url.path, contents: nil)
    let handle = try FileHandle(forWritingTo: url)
    defer { try? handle.close() }
    var block = Data("fLaC".utf8)
    block.append(Data((0..<(1024 * 1024 - 4)).map { UInt8(truncatingIfNeeded: $0 &* 31) }))
    for _ in 0..<megabytes {
        try autoreleasepool { try handle.write(contentsOf: block) }
    }
}

/// A square JPEG with enough detail in it that it does not compress to nothing.
func jpeg(side: Int) throws -> Data {
    let space = CGColorSpaceCreateDeviceRGB()
    var pixels = [UInt8](repeating: 0, count: side * side * 4)
    var seed: UInt32 = 0x9E37_79B9
    for index in 0..<(side * side) {
        seed = seed &* 1_664_525 &+ 1_013_904_223
        let x = index % side, y = index / side
        pixels[index * 4] = UInt8(truncatingIfNeeded: (x * 255 / side) ^ Int(seed >> 27))
        pixels[index * 4 + 1] = UInt8(truncatingIfNeeded: (y * 255 / side) ^ Int(seed >> 26 & 31))
        pixels[index * 4 + 2] = UInt8(truncatingIfNeeded: Int(seed >> 24))
        pixels[index * 4 + 3] = 255
    }
    let context = try XCTUnwrap(CGContext(
        data: &pixels, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
        space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
    ))
    let image = try XCTUnwrap(context.makeImage())
    let out = NSMutableData()
    let destination = try XCTUnwrap(CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil))
    CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
    XCTAssertTrue(CGImageDestinationFinalize(destination))
    return out as Data
}

func pixelSize(_ data: Data) -> (width: Int, height: Int)? {
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
          let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
          let width = properties[kCGImagePropertyPixelWidth] as? Int,
          let height = properties[kCGImagePropertyPixelHeight] as? Int
    else { return nil }
    return (width, height)
}

private func big(_ value: Int, bytes: Int) -> Data {
    Data((0..<bytes).map { UInt8(truncatingIfNeeded: value >> (8 * (bytes - 1 - $0))) })
}

private func little(_ value: Int) -> Data {
    Data((0..<4).map { UInt8(truncatingIfNeeded: value >> (8 * $0)) })
}

/// A FLAC file's metadata: stream info, any pictures placed first, comments, then the rest.
/// `pictures` are (picture type, type label, bytes). Type 3 is the front cover.
func flac(
    title: String,
    artist: String = "Artist",
    album: String = "Album",
    pictures: [(Int, String, Data)] = [],
    picturesFirst: Bool = false,
    padding: Int = 0
) -> Data {
    var blocks: [(type: UInt8, body: Data)] = [(0, Data(count: 34))]
    var comment = little(4) + Data("test".utf8)
    let rows = ["TITLE=\(title)", "ARTIST=\(artist)", "ALBUM=\(album)"]
    comment += little(rows.count)
    for row in rows { comment += little(row.utf8.count) + Data(row.utf8) }
    let art = pictures.map { kind, mime, bytes -> (type: UInt8, body: Data) in
        var body = big(kind, bytes: 4) + big(mime.utf8.count, bytes: 4) + Data(mime.utf8) + big(0, bytes: 4)
        body += big(0, bytes: 16) + big(bytes.count, bytes: 4) + bytes
        return (6, body)
    }
    if picturesFirst { blocks += art }
    blocks.append((4, comment))
    if !picturesFirst { blocks += art }
    if padding > 0 { blocks.append((1, Data(count: padding))) }
    var out = Data("fLaC".utf8)
    for (index, block) in blocks.enumerated() {
        out.append(block.type | (index == blocks.count - 1 ? 0x80 : 0))
        out += big(block.body.count, bytes: 3) + block.body
    }
    // Something after the metadata, standing in for audio.
    return out + Data(repeating: 0xAA, count: 256)
}

private func synchsafe(_ value: Int) -> Data {
    Data([UInt8(value >> 21 & 0x7F), UInt8(value >> 14 & 0x7F), UInt8(value >> 7 & 0x7F), UInt8(value & 0x7F)])
}

/// An ID3v2.3 tag in front of a little audio. `pictures` are (picture type, type label, bytes).
func id3(title: String, artist: String = "Artist", album: String = "Album", pictures: [(Int, String, Data)] = []) -> Data {
    func frame(_ id: String, _ body: Data) -> Data { Data(id.utf8) + big(body.count, bytes: 4) + Data([0, 0]) + body }
    func text(_ id: String, _ value: String) -> Data { frame(id, Data([3]) + Data(value.utf8)) }
    var frames = text("TIT2", title) + text("TPE1", artist) + text("TALB", album)
    for (kind, mime, bytes) in pictures {
        frames += frame("APIC", Data([0]) + Data(mime.utf8) + Data([0, UInt8(kind), 0]) + bytes)
    }
    return Data("ID3".utf8) + Data([3, 0, 0]) + synchsafe(frames.count) + frames + Data([0xFF, 0xFB, 0x90, 0x00])
}
