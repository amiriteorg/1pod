import Foundation
import XCTest
@testable import OnePodCore

final class ShuffleTests: XCTestCase {
    func testTheCenterPlaysAndTheRingSteersByWhereItIsTouched() {
        XCTAssertEqual(shuffleControl(x: 0, y: 0, centerRadius: 0.35), .playPause)
        XCTAssertEqual(shuffleControl(x: 0.3, y: -0.1, centerRadius: 0.35), .playPause)
        XCTAssertEqual(shuffleControl(x: 0, y: -0.7, centerRadius: 0.35), .volumeUp)
        XCTAssertEqual(shuffleControl(x: 0.1, y: 0.8, centerRadius: 0.35), .volumeDown)
        XCTAssertEqual(shuffleControl(x: -0.7, y: 0.2, centerRadius: 0.35), .previous)
        XCTAssertEqual(shuffleControl(x: 0.7, y: -0.2, centerRadius: 0.35), .next)
    }

    func testATouchPastTheRingStillCountsAndTheDiagonalCountsAsVolume() {
        XCTAssertEqual(shuffleControl(x: 1.4, y: 0.1, centerRadius: 0.35), .next)
        XCTAssertEqual(shuffleControl(x: -0.2, y: -1.6, centerRadius: 0.35), .volumeUp)
        XCTAssertEqual(shuffleControl(x: 0.6, y: 0.6, centerRadius: 0.35), .volumeDown)
        XCTAssertEqual(shuffleControl(x: -0.6, y: -0.6, centerRadius: 0.35), .volumeUp)
        // Just outside the center button is the ring, not the button.
        XCTAssertEqual(shuffleControl(x: 0.36, y: 0, centerRadius: 0.35), .next)
    }

    func testTheSwitchGoesRoundAndSaysHowSongsPlay() {
        XCTAssertEqual(ShuffleSwitch.off.next, .inOrder)
        XCTAssertEqual(ShuffleSwitch.inOrder.next, .shuffle)
        XCTAssertEqual(ShuffleSwitch.shuffle.next, .off)
        XCTAssertNil(ShuffleSwitch.off.order)
        XCTAssertEqual(ShuffleSwitch.inOrder.order, .off)
        XCTAssertEqual(ShuffleSwitch.shuffle.order, .songs)
    }

    func testTheVolumeMovesInSixteenthsAndStopsAtTheEnds() {
        XCTAssertEqual(shuffleVolume(0.5, steps: 1), 9.0 / 16)
        XCTAssertEqual(shuffleVolume(0.5, steps: -2), 6.0 / 16)
        XCTAssertEqual(shuffleVolume(1, steps: 1), 1)
        XCTAssertEqual(shuffleVolume(0, steps: -1), 0)
        // A volume between steps lands on the nearest one first.
        XCTAssertEqual(shuffleVolume(0.52, steps: 0), 8.0 / 16)
    }

    func testAPickGoesOnAtTheEndAndComesOffWhenPickedAgain() {
        let album = WatchPick.album(AlbumKey(artist: "The Wires", title: "Static Hearts"))
        var picks: [WatchPick] = [.smart(.todaysMix)]
        picks = toggled(album, in: picks)
        picks = toggled(.podcast("https://example.com/feed"), in: picks)
        XCTAssertEqual(picks, [.smart(.todaysMix), album, .podcast("https://example.com/feed")])
        picks = toggled(album, in: picks)
        XCTAssertEqual(picks, [.smart(.todaysMix), .podcast("https://example.com/feed")])
    }

    func testEachListKeepsItsOrderAndOnlyItsFiles() {
        let a = sampleTrack(id: "a", title: "A")
        let b = sampleTrack(id: "b", title: "B")
        let stream = sampleTrack(id: "server-c", title: "C")
        var gone = sampleTrack(id: "e", title: "E")
        gone.available = false
        let sizes: [String: Int64] = ["a": 10, "b": 20, "e": 5]
        let lists = watchLists([WatchList(title: "Mix", tracks: [b, a, stream, b, gone])], bytes: { sizes[$0.id.rawValue] }, budget: 1_000, limit: 10)
        XCTAssertEqual(lists.map(\.title), ["Mix"])
        XCTAssertEqual(lists[0].tracks.map(\.id.rawValue), ["b", "a"])
    }

    func testBooksAndEpisodesGoToTheWatchToo() {
        var part = sampleTrack(id: "book-1", title: "Part 1")
        part.format = .m4b
        let lists = watchLists([WatchList(title: "The Book", tracks: [part])], bytes: { _ in 400 }, budget: 1_000, limit: 10)
        XCTAssertEqual(lists.first?.tracks.map(\.id.rawValue), ["book-1"])
    }

    func testAFileInTwoListsIsCountedOnceAndAnEmptyListIsNotSent() {
        let a = sampleTrack(id: "a", title: "A")
        let b = sampleTrack(id: "b", title: "B")
        let c = sampleTrack(id: "c", title: "C")
        let sizes: [String: Int64] = ["a": 60, "b": 30, "c": 30]
        let lists = watchLists([
            WatchList(title: "One", tracks: [a, b]),
            WatchList(title: "Two", tracks: [a, c]),
            WatchList(title: "Streams", tracks: [sampleTrack(id: "server-x", title: "X")]),
        ], bytes: { sizes[$0.id.rawValue] }, budget: 100, limit: 10)
        // a and b take 90 of 100: c does not fit, but a, already sent, is in the second list too.
        XCTAssertEqual(lists.map(\.title), ["One", "Two"])
        XCTAssertEqual(lists[1].tracks.map(\.id.rawValue), ["a"])
    }

    func testATrackTooBigIsPassedOverAndSmallerOnesAfterItStillGo() {
        let list = (0..<5).map { sampleTrack(id: "s\($0)", title: "S\($0)") }
        let sizes: [String: Int64] = ["s0": 40, "s1": 70, "s2": 30, "s3": 30, "s4": 1]
        let chosen = watchLists([WatchList(title: "L", tracks: list)], bytes: { sizes[$0.id.rawValue] }, budget: 100, limit: 10)
        XCTAssertEqual(chosen[0].tracks.map(\.id.rawValue), ["s0", "s2", "s3"])
        let capped = watchLists([WatchList(title: "L", tracks: list)], bytes: { _ in 1 }, budget: 100, limit: 2)
        XCTAssertEqual(capped[0].tracks.map(\.id.rawValue), ["s0", "s1"])
    }

    func testLongTracksGoOnWhereTheyWereLeftAndSongsStartAgain() {
        XCTAssertEqual(watchResume(at: 754, duration: 3_600), 754)
        XCTAssertEqual(watchResume(at: 3_590, duration: 3_600), 0)
        XCTAssertEqual(watchResume(at: 95, duration: 240), 0)
        XCTAssertEqual(watchResume(at: nil, duration: 3_600), 0)
    }

    func testTheSyncPlanSendsWhatIsMissingAndRemovesWhatIsNotWanted() {
        let plan = watchSyncPlan(wanted: ["c", "a", "b", "a"], onWatch: ["a", "x", "w"], sending: ["b"])
        XCTAssertEqual(plan.send, ["c"])
        XCTAssertEqual(plan.remove, ["w", "x"])
        XCTAssertEqual(watchSyncPlan(wanted: [], onWatch: ["a"], sending: []), WatchSyncPlan(send: [], remove: ["a"]))
    }

    func testTheButtonSaysTheSongAndWhoItIsBy() {
        XCTAssertEqual(spokenTitle(of: sampleTrack(id: "a", title: "Velvet", artist: "Copper Line")), "Velvet, by Copper Line")
        XCTAssertEqual(spokenTitle(of: sampleTrack(id: "a", title: "Velvet", artist: " ")), "Velvet")
        XCTAssertEqual(spokenTitle(of: sampleTrack(id: "a", title: "Velvet", artist: "Unknown artist")), "Velvet")
        XCTAssertTrue(spokenTitle(of: nil).contains("Settings, Advanced, Apple Watch"))
    }
}
