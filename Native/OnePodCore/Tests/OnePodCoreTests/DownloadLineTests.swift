import XCTest
@testable import OnePodCore

final class DownloadLineTests: XCTestCase {
    private func keys<Job>(_ entries: [DownloadLine<Job>.Entry]) -> [String] { entries.map(\.key) }

    func testOneRunsAtATimeAndTheRestWaitInTheOrderPicked() throws {
        var line = DownloadLine<String>()
        XCTAssertTrue(line.isEmpty)
        guard case .started(let first) = line.add("album/1", "Blue") else { return XCTFail("the first starts at once") }
        XCTAssertEqual(first.key, "album/1")
        XCTAssertEqual(first.job, "Blue")
        guard case .waiting = line.add("playlist/7", "Road") else { return XCTFail("the second waits") }
        guard case .waiting = line.add("album/2", "Green") else { return XCTFail("the third waits") }
        XCTAssertEqual(keys(line.running), ["album/1"])
        XCTAssertEqual(keys(line.waiting), ["playlist/7", "album/2"])

        // Each row says where it stands, and one not in the line says nothing.
        XCTAssertEqual(line.hint("album/1"), "…")
        line.count(first.ticket, done: 3, of: 12)
        XCTAssertEqual(line.hint("album/1"), "3 of 12")
        XCTAssertEqual(line.hint("playlist/7"), "Waiting")
        XCTAssertEqual(line.hint("album/2"), "Waiting")
        XCTAssertNil(line.hint("album/3"))

        // The first ends, and the next in line runs.
        let next = line.finish(first.ticket)
        XCTAssertEqual(keys(next), ["playlist/7"])
        XCTAssertEqual(next.first?.job, "Road")
        XCTAssertEqual(keys(line.running), ["playlist/7"])
        XCTAssertEqual(line.hint("playlist/7"), "…", "a new one has not counted yet")
        XCTAssertNil(line.hint("album/1"))
        let last = line.finish(try XCTUnwrap(next.first).ticket)
        XCTAssertEqual(keys(last), ["album/2"])
        XCTAssertEqual(line.finish(try XCTUnwrap(last.first).ticket).count, 0)
        XCTAssertTrue(line.isEmpty)
    }

    func testPickingOneAlreadyInTheLineAddsNothing() {
        var line = DownloadLine<Int>()
        _ = line.add("Music/Live", 1)
        _ = line.add("Music/Demos", 2)
        guard case .already(running: true) = line.add("Music/Live", 3) else { return XCTFail("the running one is in line") }
        guard case .already(running: false) = line.add("Music/Demos", 4) else { return XCTFail("the waiting one is in line") }
        XCTAssertEqual(keys(line.running), ["Music/Live"])
        XCTAssertEqual(keys(line.waiting), ["Music/Demos"])
        XCTAssertEqual(line.waiting.first?.job, 2, "the first pick stands")
        XCTAssertTrue(line.contains("Music/Live"))
        XCTAssertTrue(line.isRunning("Music/Live"))
        XCTAssertTrue(line.isWaiting("Music/Demos"))
        XCTAssertFalse(line.contains("Music"))
    }

    func testSeveralLanesRunTogetherAndAFreedLaneTakesTheNext() throws {
        var line = DownloadLine<String>(lanes: 3)
        var started: [DownloadLine<String>.Entry] = []
        for episode in ["e1", "e2", "e3", "e4", "e5"] {
            if case .started(let entry) = line.add(episode, episode) { started.append(entry) }
        }
        XCTAssertEqual(keys(started), ["e1", "e2", "e3"])
        XCTAssertEqual(keys(line.waiting), ["e4", "e5"])
        // The second one ends first. The first waiting takes its lane.
        XCTAssertEqual(keys(line.finish(started[1].ticket)), ["e4"])
        XCTAssertEqual(keys(line.running), ["e1", "e3", "e4"])
        XCTAssertEqual(line.hint("e5"), "Waiting")
        XCTAssertEqual(keys(line.finish(started[0].ticket)), ["e5"])
        XCTAssertEqual(line.finish(started[2].ticket).count, 0)
        XCTAssertEqual(keys(line.running), ["e4", "e5"])
        // A line of no lanes would never run anything, so it has one.
        XCTAssertEqual(DownloadLine<String>(lanes: 0).lanes, 1)
    }

    func testSigningOutEmptiesTheLineAndTheStoppedOneCannotMoveItOn() throws {
        var line = DownloadLine<String>()
        guard case .started(let stopped) = line.add("album/1", "Blue") else { return XCTFail() }
        _ = line.add("album/2", "Green")
        let halted = line.clear()
        XCTAssertEqual(keys(halted), ["album/1"], "the running one is handed back, to be stopped")
        XCTAssertTrue(line.isEmpty)
        XCTAssertNil(line.hint("album/2"))

        // Signed in again, the same album is picked before the stopped one has wound down.
        guard case .started(let again) = line.add("album/1", "Blue") else { return XCTFail("an empty line starts it at once") }
        XCTAssertNotEqual(again.ticket, stopped.ticket)
        _ = line.add("album/3", "Red")
        // The stopped one ends late. It neither counts nor moves the line on.
        line.count(stopped.ticket, done: 9, of: 10)
        XCTAssertEqual(line.finish(stopped.ticket).count, 0)
        XCTAssertEqual(keys(line.running), ["album/1"])
        XCTAssertEqual(line.hint("album/1"), "…")
        XCTAssertEqual(line.hint("album/3"), "Waiting")
    }

    func testCancellingOneTakesItOutAndTheNextRuns() throws {
        var line = DownloadLine<String>(lanes: 2)
        for name in ["a", "b", "c", "d"] { _ = line.add(name, name) }
        XCTAssertNil(line.leave("d").stopped, "one that waits has nothing to stop")
        XCTAssertFalse(line.contains("d"))
        let left = line.leave("a")
        XCTAssertEqual(left.stopped?.key, "a")
        XCTAssertEqual(left.started.map(\.key), ["c"])
        XCTAssertEqual(line.running.map(\.key), ["b", "c"])
        XCTAssertTrue(line.leave("nothing").started.isEmpty)
        guard case .started = line.add("a", "a") else {
            // Both lanes are taken, so it waits; it can be asked for again.
            XCTAssertTrue(line.isWaiting("a"))
            return
        }
        XCTFail("both lanes are taken")
    }
}
