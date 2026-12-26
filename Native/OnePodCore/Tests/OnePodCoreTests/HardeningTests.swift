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
}
