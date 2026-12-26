import XCTest
@testable import OnePodCore

/// Things that went wrong with real files, feeds, servers and full phones, each kept from coming back.
final class HardeningTests: XCTestCase {
    // MARK: Heard to the end

    func testNotingThePlaceOfAFinishedEpisodeAtItsEndLeavesItPlayed() {
        let id = TrackID(rawValue: "ep")!
        var points = ResumePoints()
        points.note(id, position: 3500, duration: 3600, atMillis: 1)
        points.finished(id, atMillis: 2)
        // The last episode of a list stays loaded at its end. Leaving the app notes the place again.
        points.note(id, position: 3600, duration: 3600, atMillis: 3)
        XCTAssertEqual(points.state(id), .played)
        points.note(id, position: 3590, duration: 3600, atMillis: 4)
        XCTAssertEqual(points.state(id), .played)
        points.note(id, position: 60, duration: 3600, atMillis: 5)
        XCTAssertEqual(points.state(id), .inProgress(left: 3540), "heard again from near its start")
    }

    func testAFinishedBookStaysFinishedWhileItSitsAtItsEnd() {
        let last = TrackID(rawValue: "p2")!
        let first = TrackID(rawValue: "p1")!
        let done = AudiobookBookmark(trackID: first, position: 0, duration: 0, updatedAtMillis: 5, finished: true)
        XCTAssertEqual(bookmarkNoting(done, track: last, position: 600, duration: 600, atMillis: 9), done)
        let again = bookmarkNoting(done, track: first, position: 40, duration: 600, atMillis: 10)
        XCTAssertFalse(again.finished)
        XCTAssertEqual(again.position, 40)
        XCTAssertFalse(bookmarkNoting(nil, track: last, position: 600, duration: 600, atMillis: 9).finished)
    }

    func testABookLeftAtTheEdgeOfAPartIsStillStarted() {
        let parts = (1...20).map { sampleTrack(id: "p\($0)", title: "Part \($0)", number: $0) }
        let book = Audiobook(key: BookKey(author: "A", title: "B"), title: "B", author: "A", tracks: parts)
        func mark(_ part: Int, _ position: TimeInterval) -> AudiobookBookmark {
            AudiobookBookmark(trackID: parts[part - 1].id, position: position, duration: 600, updatedAtMillis: 1)
        }
        // A second into part seven: the book goes on there.
        XCTAssertEqual(resumePlace(in: book, bookmark: mark(7, 1)), BookPlace(part: 6, position: 1))
        XCTAssertEqual(audiobookRowHint(book, bookmark: mark(7, 1)), "Part 7/20")
        // Three seconds before the end of part six: part seven is next.
        XCTAssertEqual(resumePlace(in: book, bookmark: mark(6, 597)), BookPlace(part: 6, position: 0))
        XCTAssertEqual(audiobookRowHint(book, bookmark: mark(6, 597)), "Part 7/20")
        XCTAssertEqual(resumePlace(in: book, bookmark: mark(6, 300)), BookPlace(part: 5, position: 300))
        // Not begun, at the very end, finished, or a part that is gone.
        XCTAssertNil(resumePlace(in: book, bookmark: mark(1, 1)))
        XCTAssertNil(resumePlace(in: book, bookmark: mark(20, 598)))
        XCTAssertNil(resumePlace(in: book, bookmark: nil))
        XCTAssertNil(resumePlace(in: book, bookmark: AudiobookBookmark(trackID: parts[6].id, position: 90, duration: 600, updatedAtMillis: 1, finished: true)))
        XCTAssertNil(resumePlace(in: book, bookmark: AudiobookBookmark(trackID: TrackID(rawValue: "gone")!, position: 90, duration: 600, updatedAtMillis: 1)))
        let single = Audiobook(key: book.key, title: "B", author: "A", tracks: [parts[0]])
        XCTAssertNil(resumePlace(in: single, bookmark: mark(1, 597)))
        XCTAssertEqual(resumePlace(in: single, bookmark: mark(1, 300)), BookPlace(part: 0, position: 300))
    }

    // MARK: Lists with a missing file

    private func playing(_ tracks: [Track], at index: Int) throws -> (PlaybackController, ManualEngine) {
        let engine = ManualEngine()
        let controller = PlaybackController(engine: engine)
        try controller.play(tracks[index], url: Self.file(tracks[index])!, collection: .owned, at: index)
        return (controller, engine)
    }

    private static func file(_ track: Track) -> URL? {
        track.available ? URL(fileURLWithPath: "/music/\(track.id.rawValue).mp3") : nil
    }

    func testASongWhoseFileIsGoneIsPassedOver() throws {
        var list = (1...4).map { sampleTrack(id: "s\($0)", title: "Song \($0)", number: $0) }
        list[1].available = false
        let (controller, engine) = try playing(list, at: 0)
        try controller.advanceAfterEnd(tracks: list, url: Self.file)
        XCTAssertEqual(controller.track?.id.rawValue, "s3", "the list goes on past the missing song")
        XCTAssertTrue(engine.isPlaying)
        XCTAssertEqual(controller.listIndex, 2)
        engine.position = 1
        try controller.skip(delta: -1, tracks: list, url: Self.file)
        XCTAssertEqual(controller.track?.id.rawValue, "s1")
        try controller.skip(delta: 1, tracks: list, url: Self.file)
        XCTAssertEqual(controller.track?.id.rawValue, "s3")
    }

    func testAListWhoseRestIsGoneStopsAndRepeatAllComesRound() throws {
        var list = (1...3).map { sampleTrack(id: "s\($0)", title: "Song \($0)", number: $0) }
        list[1].available = false
        list[2].available = false
        let (controller, engine) = try playing(list, at: 0)
        engine.position = 30
        try controller.advanceAfterEnd(tracks: list, url: Self.file)
        XCTAssertFalse(engine.isPlaying)
        XCTAssertEqual(controller.track?.id.rawValue, "s1")
        engine.play()
        try controller.advanceAfterEnd(tracks: list, url: Self.file, repeatMode: .all)
        XCTAssertTrue(engine.isPlaying, "repeat all plays the one song there is, again")
        XCTAssertEqual(engine.position, 0)
    }

    func testNextInAListOfOneSongStartsItAgain() throws {
        let list = [sampleTrack(id: "only")]
        let (controller, engine) = try playing(list, at: 0)
        engine.position = 20
        try controller.skip(delta: 1, tracks: list, url: Self.file)
        XCTAssertEqual(engine.position, 0)
        XCTAssertTrue(engine.isPlaying)
        engine.position = 20
        controller.pause()
        try controller.skip(delta: 1, tracks: list, url: Self.file)
        XCTAssertEqual(engine.position, 0)
        XCTAssertFalse(engine.isPlaying, "paused, it stays paused")
    }

    // MARK: A full phone, and files that went missing

    func testAFullPhoneIsCalledFullHoweverTheSystemSaysIt() {
        let posix = NSError(domain: NSPOSIXErrorDomain, code: 28)
        XCTAssertEqual(importFailure(for: NSError(domain: NSCocoaErrorDomain, code: 640, userInfo: [NSUnderlyingErrorKey: posix])), .noSpace)
        XCTAssertEqual(importFailure(for: NSError(domain: NSCocoaErrorDomain, code: 512, userInfo: [NSUnderlyingErrorKey: posix])), .noSpace)
        XCTAssertEqual(importFailure(for: NSError(domain: NSCocoaErrorDomain, code: 260)), .unreadable)
    }

    func testACopyThatFailsLeavesNothingBehind() throws {
        let root = try Fixture.makeRoot()
        // A folder opens and cannot be read as a file, so the copy fails after its destination was made.
        let folder = root.appendingPathComponent("album.mp3", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let scratch = root.appendingPathComponent("scratch")
        XCTAssertThrowsError(try stageCopy(of: folder, into: scratch))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: scratch.path), [])
    }

    func testASongWhoseFileIsGoneCanBeAddedAgainAndKeepsItsPlaceInPlaylists() throws {
        let store = try LibraryStore(root: try Fixture.makeRoot())
        let file = Fixture.audio.appendingPathComponent("glass.mp3")
        let source = ImportSource(relativePath: "Album/glass.mp3", modifiedAtMillis: 5, fileURL: file)
        let id = try XCTUnwrap(store.import([source]).added.first)
        let size = try XCTUnwrap(store.ownedTracks().first?.byteLength)
        XCTAssertEqual(try store.imported(relativePath: "Album/glass.mp3", byteLength: size, modifiedAtMillis: 5), id)
        try FileManager.default.removeItem(at: store.fileURL(for: id))
        XCTAssertEqual(try store.ownedTracks().map(\.available), [false])
        XCTAssertNil(try store.imported(relativePath: "Album/glass.mp3", byteLength: size, modifiedAtMillis: 5), "it has to be copied again")
        XCTAssertEqual(try store.import([source]).added, [id], "the same song, under the id playlists know it by")
        XCTAssertEqual(try store.ownedTracks().map(\.available), [true])
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: id)), try Data(contentsOf: file))
        XCTAssertEqual(try store.import([source]).duplicates, [id])
    }

    func testCoversPushedOutByNewerOnesAreNotReadAgainAtEveryLaunch() throws {
        let root = try Fixture.makeRoot()
        var minted = 0
        let store = try LibraryStore(
            root: root, files: POSIXFileStaging(root: root),
            mintID: { minted += 1; return TrackID(rawValue: "t\(minted)")! },
            artworkBudget: ArtworkBudget(totalBytes: 3000)
        )
        func cover(_ byte: UInt8) throws -> EmbeddedArtwork {
            try XCTUnwrap(EmbeddedArtwork(mime: "image/jpeg", bytes: Data([0xFF, 0xD8, 0xFF, 0xE0]) + Data(repeating: byte, count: 996)))
        }
        for number in 1...4 {
            let file = root.appendingPathComponent("s\(number).mp3")
            try Data(repeating: UInt8(number), count: 100 + number).write(to: file)
            _ = try store.import([ImportSource(relativePath: "A/s\(number).mp3", modifiedAtMillis: 1, fileURL: file, tags: AudioTags(title: "s\(number)", artwork: try cover(UInt8(number))))])
        }
        XCTAssertEqual(try store.tracksWithArtwork().count, 3)
        XCTAssertEqual(try store.artworkBacklog().map(\.id.rawValue), [])
        XCTAssertNil(try store.artwork(for: TrackID(rawValue: "t1")!))
        // Given again, it is kept again.
        XCTAssertTrue(try store.storeArtwork(try cover(9), for: TrackID(rawValue: "t1")!, addedAtMillis: 1))
        XCTAssertNotNil(try store.artwork(for: TrackID(rawValue: "t1")!))
    }
}
