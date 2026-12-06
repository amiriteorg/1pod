import XCTest

/// Presses on the player land on the parts they show. The places below repeat `ShuffleGeometry`
/// in the watch app: the time's band at the top, then the photographed front, a little wider
/// than tall, with the parts on its top edge standing above it, centered in what is left.
final class ShuffleUITests: XCTestCase {
    private var app: XCUIApplication!
    private var player: XCUIElement!

    override func setUp() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch()
        player = app.descendants(matching: .any)["1Pod"]
        XCTAssertTrue(player.waitForExistence(timeout: 15))
    }

    /// A point on the player, in shares of the front's width: `x` across from its left edge and
    /// `y` down from its top edge, above it when negative.
    private func tap(x: CGFloat, y: CGFloat) {
        point(x: x, y: y).tap()
    }

    /// The same point, held down for a while.
    private func hold(x: CGFloat, y: CGFloat, for seconds: TimeInterval) {
        point(x: x, y: y).press(forDuration: seconds)
    }

    private func point(x: CGFloat, y: CGFloat) -> XCUICoordinate {
        let size = app.windows.firstMatch.frame.size
        let top = size.height * 0.155
        let room = size.height - top - size.height * 0.03
        let tall = 1 / 1.0899 + 0.0095
        let unit = min(size.width * 0.94, room / tall)
        let left = (size.width - unit) / 2
        let faceTop = top + (room - unit * tall) / 2 + unit * 0.0095
        let point = CGVector(dx: (left + x * unit) / size.width, dy: (faceTop + y * unit) / size.height)
        return app.windows.firstMatch.coordinate(withNormalizedOffset: point)
    }

    /// The ring's middle and its outer radius, as `make-watch-face.py` measured them.
    private let padX: CGFloat = 0.4991
    private var padCenterY: CGFloat { 0.4576 }
    private let ring: CGFloat = 0.3906
    /// The switch's knob stands above the top edge, right of the middle.
    private func flip() { tap(x: 0.823, y: -0.04) }
    /// The button that says the song, on the top edge a little right of the middle.
    private let talk = CGPoint(x: 0.598, y: -0.04)

    /// Back to everything on the watch, through the list menu, as a listener would.
    private func chooseAllSongs() {
        guard state().contains("List: "), !state().contains("List: All Songs") else { return }
        hold(x: talk.x, y: talk.y, for: 1.3)
        waitFor("Choosing a list: ")
        for _ in 0..<12 where !state().contains("Choosing a list: All Songs") {
            tap(x: padX - ring * 0.75, y: padCenterY)
            usleep(300_000)
        }
        tap(x: padX, y: padCenterY)
        waitFor("List: All Songs")
    }

    private func state() -> String { player.value as? String ?? "" }

    /// Keeps what the screen shows now with the test's results, to look at afterwards.
    private func keep(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func volume() -> Int? {
        let text = state()
        guard let range = text.range(of: #"Volume (\d+) of 16"#, options: .regularExpression) else { return nil }
        return Int(text[range].split(separator: " ")[1])
    }

    private func waitFor(_ text: String, file: StaticString = #filePath, line: UInt = #line) {
        let found = NSPredicate { _, _ in self.state().contains(text) }
        let wait = XCTNSPredicateExpectation(predicate: found, object: nil)
        XCTAssertEqual(XCTWaiter().wait(for: [wait], timeout: 5), .completed, "expected \(text) in \(state())", file: file, line: line)
    }

    func testTheVolumeKeysAndTheSwitch() throws {
        // The switch goes round to Play in order first, whatever it was left at.
        for _ in 0..<3 where !state().hasPrefix("Play in order") { flip(); usleep(400_000) }
        waitFor("Play in order")

        let before = try XCTUnwrap(volume())
        tap(x: padX, y: padCenterY - ring * 0.7)
        keep("volume up, pressed")
        waitFor("Volume \(min(16, before + 1)) of 16")
        tap(x: padX, y: padCenterY + ring * 0.7)
        tap(x: padX, y: padCenterY + ring * 0.7)
        waitFor("Volume \(max(0, min(16, before + 1) - 2)) of 16")

        flip()
        waitFor("Shuffle")
        flip()
        waitFor("Off")
        // Switched off, the pad does nothing.
        let off = volume()
        tap(x: padX, y: padCenterY - ring * 0.7)
        usleep(500_000)
        XCTAssertEqual(volume(), off)
        flip()
        waitFor("Play in order")
    }

    func testTheCenterPlaysAndTheSidesMoveThroughTheSongs() throws {
        guard !state().contains("No songs") else { throw XCTSkip("No songs on this watch Simulator. Copy some in first; the Simulator does not deliver WatchConnectivity files.") }
        for _ in 0..<3 where !state().hasPrefix("Play in order") { flip(); usleep(400_000) }
        chooseAllSongs()
        let first = state()
        tap(x: padX, y: padCenterY)
        waitFor("Playing ")
        keep("playing")
        tap(x: padX + ring * 0.75, y: padCenterY)
        let moved = NSPredicate { _, _ in self.state().contains("Playing ") && self.state() != first.replacingOccurrences(of: "Paused on ", with: "Playing ") }
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: moved, object: nil)], timeout: 5), .completed, state())
        tap(x: padX, y: padCenterY)
        waitFor("Paused on ")
    }

    /// Every part held down in turn, for a screen recording of this test: the four sides of the
    /// ring, the center, the button on top, and the knob slid through its places.
    func testEachPartGoesDownWhileHeldAndTheKnobSlides() throws {
        for _ in 0..<3 where !state().hasPrefix("Play in order") { flip(); usleep(400_000) }
        let before = try XCTUnwrap(volume())
        hold(x: padX, y: padCenterY - ring * 0.7, for: 1.2)
        waitFor("Volume \(min(16, before + 1)) of 16")
        hold(x: padX + ring * 0.75, y: padCenterY, for: 1.2)
        hold(x: padX, y: padCenterY + ring * 0.7, for: 1.2)
        hold(x: padX - ring * 0.75, y: padCenterY, for: 1.2)
        hold(x: padX, y: padCenterY, for: 1.2)
        waitFor("Playing ")
        tap(x: padX, y: padCenterY)
        waitFor("Paused on ")
        // A short hold on the button on top says the song; it does not open the list menu.
        hold(x: talk.x, y: talk.y, for: 0.4)
        XCTAssertFalse(state().contains("Choosing a list"), state())
        flip()
        waitFor("Shuffle")
        flip()
        waitFor("Off")
        flip()
        waitFor("Play in order")
    }

    /// The button on top, held for the screen recording: it goes into the case and comes back up.
    func testTheButtonOnTopGoesInWhileHeld() throws {
        usleep(800_000)
        hold(x: talk.x, y: talk.y, for: 0.6)
        usleep(800_000)
    }

    /// Held, the button on top opens the list menu, as on the player it looks like: back and next
    /// step through the lists, the center chooses one, and it plays from its start.
    func testHoldingTheButtonOnTopChoosesAList() throws {
        guard !state().contains("No songs") else { throw XCTSkip("No songs on this watch Simulator.") }
        for _ in 0..<3 where !state().hasPrefix("Play in order") { flip(); usleep(400_000) }
        hold(x: talk.x, y: talk.y, for: 1.3)
        waitFor("Choosing a list: ")
        let opened = state()
        tap(x: padX + ring * 0.75, y: padCenterY)
        let moved = NSPredicate { _, _ in self.state().contains("Choosing a list: ") && self.state() != opened }
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: moved, object: nil)], timeout: 5), .completed, state())
        guard let range = state().range(of: #"Choosing a list: [^.]+"#, options: .regularExpression) else { return XCTFail(state()) }
        let name = String(state()[range].dropFirst("Choosing a list: ".count))
        tap(x: padX, y: padCenterY)
        waitFor("List: \(name)")
        XCTAssertFalse(state().contains("Choosing a list"), state())
        // A press on the button on top with the menu open closes it and keeps the list.
        hold(x: talk.x, y: talk.y, for: 1.3)
        waitFor("Choosing a list: \(name)")
        tap(x: talk.x, y: talk.y)
        waitFor("List: \(name)")
    }
}
