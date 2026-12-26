import XCTest
@testable import OnePodCore

final class SleepTimerTests: XCTestCase {
    func testTheTimerRunsDownFadesAndGoesOff() throws {
        var timer = SleepTimer()
        let start = Date(timeIntervalSince1970: 1_000)
        XCTAssertNil(timer.left(at: start))
        XCTAssertEqual(timer.level(at: start), 1)
        XCTAssertFalse(timer.isDue(at: start))
        timer.set(.min15, at: start)
        XCTAssertEqual(timer.left(at: start + 60), 840)
        XCTAssertEqual(timer.level(at: start + 60), 1)
        XCTAssertEqual(timer.level(at: start + 900 - SleepTimer.fade / 2), 0.5, accuracy: 0.001)
        XCTAssertFalse(timer.isDue(at: start + 899))
        XCTAssertTrue(timer.isDue(at: start + 900))
        XCTAssertEqual(timer.level(at: start + 1_000), 0)
        XCTAssertEqual(timer.left(at: start + 1_000), 0)
        timer.set(.off, at: start + 1_000)
        XCTAssertFalse(timer.isDue(at: start + 2_000))
        XCTAssertEqual(timer.level(at: start + 2_000), 1)
    }

    func testTheTimerCanWaitForTheSongToEnd() {
        var timer = SleepTimer()
        XCTAssertFalse(timer.trackEnded())
        timer.set(.endOfTrack, at: Date(timeIntervalSince1970: 0))
        XCTAssertNil(timer.left(at: Date(timeIntervalSince1970: 9_999)))
        XCTAssertFalse(timer.isDue(at: Date(timeIntervalSince1970: 9_999)))
        XCTAssertTrue(timer.trackEnded())
        XCTAssertEqual(timer.setting, .off, "once")
        timer.set(.min30, at: Date(timeIntervalSince1970: 0))
        XCTAssertFalse(timer.trackEnded(), "a timed one lets the list go on")
    }

    func testTheWheelStepsThroughTheTimesAndStopsAtTheEnds() {
        XCTAssertEqual(SleepSetting.off.stepped(by: 1), .endOfTrack)
        XCTAssertEqual(SleepSetting.off.stepped(by: 3), .min30)
        XCTAssertEqual(SleepSetting.off.stepped(by: -1), .off)
        XCTAssertEqual(SleepSetting.min120.stepped(by: 4), .min120)
        XCTAssertEqual(SleepSetting.allCases.map(\.title), ["Off", "End of song", "15 min", "30 min", "45 min", "60 min", "90 min", "2 hours"])
        // A press goes round.
        XCTAssertEqual(SleepSetting.min120.next, .off)
    }

    func testAChapterPlayedThroughIsTheEndOfAPartOfABook() {
        let chapters = [AudioChapter(title: "One", start: 0), AudioChapter(title: "Two", start: 100), AudioChapter(title: "Three", start: 101)]
        XCTAssertTrue(playedIntoNextChapter(from: 99.9, to: 100.1, chapters: chapters))
        XCTAssertFalse(playedIntoNextChapter(from: 99, to: 99.2, chapters: chapters))
        XCTAssertFalse(playedIntoNextChapter(from: 40, to: 100, chapters: chapters), "a jump")
        XCTAssertFalse(playedIntoNextChapter(from: 100.1, to: 99.9, chapters: chapters), "a step back")
        XCTAssertFalse(playedIntoNextChapter(from: 1, to: 1.2, chapters: []))
    }
}
