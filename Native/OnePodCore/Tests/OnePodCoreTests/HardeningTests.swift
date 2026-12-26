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
}
