import XCTest
@testable import OnePodCore

/// Long lists under a fast wheel.
final class WheelSpinTests: XCTestCase {
    /// Turns the wheel one step at a time at a pace, and says how far the list moved.
    private func turn(_ spin: inout WheelSpin, steps: Int, perSecond: Double, count: Int, from start: TimeInterval) -> (rows: Int, end: TimeInterval) {
        var now = start
        var rows = 0
        for _ in 0..<abs(steps) {
            now += 1 / perSecond
            rows += spin.rows(steps: steps.signum(), count: count, at: now)
        }
        return (rows, now)
    }

    func testASlowTurnMovesOneRowAStepInAnyList() {
        var spin = WheelSpin()
        XCTAssertEqual(turn(&spin, steps: 96, perSecond: 8, count: 10_000, from: 0).rows, 96)
        XCTAssertEqual(spin.stride, 1)
    }

    func testAShortListIsNeverRushed() {
        var spin = WheelSpin()
        XCTAssertEqual(turn(&spin, steps: 200, perSecond: 40, count: WheelSpin.longList, from: 0).rows, 200)
    }

    func testAFastTurnCrossesALongList() {
        for (count, turns) in [(500, 8), (5_000, 10), (40_000, 45)] {
            var spin = WheelSpin()
            var now = 0.0
            var row = 0
            var steps = 0
            while row < count {
                now += 1.0 / 30
                row += spin.rows(steps: 1, count: count, at: now)
                steps += 1
            }
            XCTAssertLessThanOrEqual(steps, turns * WheelGesture.stops, "\(count) rows")
        }
    }

    func testTheFirstFastTurnStaysClose() {
        // A flick through the next screen or two must not throw the list.
        var spin = WheelSpin()
        XCTAssertLessThan(turn(&spin, steps: 12, perSecond: 30, count: 5_000, from: 0).rows, 20)
    }

    func testSlowingDownPutsTheListBackInHand() {
        var spin = WheelSpin()
        let fast = turn(&spin, steps: 120, perSecond: 30, count: 5_000, from: 0)
        XCTAssertGreaterThan(spin.stride, 10)
        // Four slow steps later a step is a row again.
        let slow = turn(&spin, steps: 8, perSecond: 5, count: 5_000, from: fast.end)
        XCTAssertEqual(spin.stride, 1)
        XCTAssertEqual(turn(&spin, steps: 3, perSecond: 5, count: 5_000, from: slow.end).rows, 3)
    }

    func testTurningBackAndRestingStartAfresh() {
        var spin = WheelSpin()
        let fast = turn(&spin, steps: 120, perSecond: 30, count: 5_000, from: 0)
        var back = spin
        XCTAssertEqual(back.rows(steps: -1, count: 5_000, at: fast.end + 0.03), -1)
        var rested = spin
        XCTAssertEqual(rested.rows(steps: 1, count: 5_000, at: fast.end + 1), 1)
        // The clock standing still, as when several steps arrive at once, breaks nothing.
        XCTAssertEqual(rested.rows(steps: 0, count: 5_000, at: fast.end + 1), 0)
        XCTAssertGreaterThan(rested.rows(steps: 2, count: 5_000, at: fast.end + 1), 0)
    }

    func testTheLetterIsTheOneTheListIsSortedBy() {
        XCTAssertEqual(["The Beatles", "Émilie", "björk", "2Pac", "...And Justice", "  ", "A", "Ärzte", "東京"].map(indexLetter), ["B", "E", "B", "#", "#", "#", "A", "A", "東"])
    }
}
