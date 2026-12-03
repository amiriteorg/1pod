import XCTest
@testable import OnePodCore

final class WheelAndTagTests: XCTestCase {
    func testTwentyFourExactStepsCompleteARevolution() {
        var gesture = WheelGesture(angle: -.pi)
        var angle = -Double.pi
        var total = 0
        for _ in 0..<WheelGesture.stops {
            angle += WheelGesture.step
            if angle > .pi { angle -= 2 * .pi }
            total += gesture.rotate(to: angle)
        }
        XCTAssertEqual(total, 24)
        XCTAssertEqual(gesture.remainder, 0, accuracy: 1e-9)
    }

    func testClockwiseCrossesTheAngleDiscontinuityByOneStop() {
        var gesture = WheelGesture(angle: 3.1)
        XCTAssertEqual(gesture.rotate(to: -3.1), 0)
        let next = -3.1 + WheelGesture.step
        XCTAssertEqual(gesture.rotate(to: next), 1)
    }

    func testReversalHalfwayBetweenStopsCancels() {
        var gesture = WheelGesture(angle: 0)
        XCTAssertEqual(gesture.rotate(to: WheelGesture.step / 2), 0)
        XCTAssertFalse(gesture.moved)
        XCTAssertEqual(gesture.rotate(to: 0), 0)
        XCTAssertEqual(gesture.remainder, 0, accuracy: 1e-9)
    }

    func testDragPastTheThresholdSuppressesAFollowingTap() {
        var gesture = WheelGesture(angle: 0)
        _ = gesture.rotate(to: 0.2)
        XCTAssertTrue(gesture.moved)
        XCTAssertGreaterThan(gesture.distance, WheelGesture.dragThreshold)
    }

    func testSessionRevolutionAndWrapThenLiftAddsNoControl() {
        var session = WheelSession()
        var angle = -Double.pi
        _ = session.send(.down(WheelPoint(angle: angle, unitRadius: 0.4)), diameter: 320)
        var total = 0
        for _ in 0..<WheelGesture.stops {
            angle += WheelGesture.step
            if angle > .pi { angle -= 2 * .pi }
            total += session.send(.move(WheelPoint(angle: angle, unitRadius: 0.4)), diameter: 320).steps
        }
        XCTAssertEqual(total, 24)
        let lift = session.send(.up(WheelPoint(angle: angle, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(lift.steps, 0)
        XCTAssertNil(lift.action)
        XCTAssertFalse(lift.centerDown)

        var wrapped = WheelSession()
        _ = wrapped.send(.down(WheelPoint(angle: 3.1, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(wrapped.send(.move(WheelPoint(angle: -3.1, unitRadius: 0.4)), diameter: 320).steps, 0)
        let across = wrapped.send(.move(WheelPoint(angle: -3.1 + WheelGesture.step, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(across.steps, 1)
        XCTAssertNil(wrapped.send(.up(WheelPoint(angle: -3.1 + WheelGesture.step, unitRadius: 0.4)), diameter: 320).action)
    }

    func testReversalHalfwayThenLiftDoesNotSkip() {
        var session = WheelSession()
        let origin = WheelPoint(angle: 0, unitRadius: 0.4)
        _ = session.send(.down(origin), diameter: 320)
        XCTAssertEqual(session.send(.move(WheelPoint(angle: WheelGesture.step / 2, unitRadius: 0.4)), diameter: 320).steps, 0)
        XCTAssertEqual(session.send(.move(origin), diameter: 320).steps, 0)
        let lift = session.send(.up(origin), diameter: 320)
        XCTAssertEqual(lift.steps, 0)
        XCTAssertNil(lift.action)
    }

    func testRapidSpinThenLiftStopsWhereTheFingerStops() {
        var clockwise = WheelSession()
        _ = clockwise.send(.down(WheelPoint(angle: 0, unitRadius: 0.4)), diameter: 320)
        let forward = clockwise.send(.move(WheelPoint(angle: WheelGesture.step * 10.4, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(forward.steps, 10)
        let forwardLift = clockwise.send(.up(WheelPoint(angle: WheelGesture.step * 10.4, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(forwardLift.steps, 0)
        XCTAssertNil(forwardLift.action)

        var backward = WheelSession()
        _ = backward.send(.down(WheelPoint(angle: 0, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(backward.send(.move(WheelPoint(angle: -WheelGesture.step * 10.4, unitRadius: 0.4)), diameter: 320).steps, -10)

        var partial = WheelSession()
        _ = partial.send(.down(WheelPoint(angle: 0, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(partial.send(.move(WheelPoint(angle: WheelGesture.step * 1.4, unitRadius: 0.4)), diameter: 320).steps, 1)
        let partialLift = partial.send(.up(WheelPoint(angle: WheelGesture.step * 1.4, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(partialLift.steps, 0)
        XCTAssertNil(partialLift.action)

        var jump = WheelSession()
        _ = jump.send(.down(WheelPoint(angle: 3.0, unitRadius: 0.42)), diameter: 320)
        let landed = wrapAngle(3.0 + WheelGesture.step * 5)
        XCTAssertEqual(jump.send(.move(WheelPoint(angle: landed, unitRadius: 0.42)), diameter: 320).steps, 5)
        XCTAssertNil(jump.send(.up(WheelPoint(angle: landed, unitRadius: 0.42)), diameter: 320).action)
    }

    func testLiftAfterDragDoesNotSelectOrSkip() {
        for angle in [0.0, Double.pi, -.pi / 2, Double.pi / 2] {
            var session = WheelSession()
            let origin = WheelPoint(angle: angle, unitRadius: 0.34)
            _ = session.send(.down(origin), diameter: 320)
            let moved = session.send(.move(WheelPoint(angle: angle + 0.4, unitRadius: 0.34)), diameter: 320)
            XCTAssertGreaterThan(moved.steps, 0)
            let lift = session.send(.up(origin), diameter: 320)
            XCTAssertNil(lift.action)
            XCTAssertEqual(lift.steps, 0)
        }
    }

    func testTapReachesEveryControlAndASmallWobbleStillTaps() {
        let taps = [
            (WheelPoint(angle: -.pi / 2, unitRadius: 0.34), WheelControl.menu),
            (WheelPoint(angle: .pi, unitRadius: 0.34), WheelControl.previous),
            (WheelPoint(angle: 0, unitRadius: 0.34), WheelControl.next),
            (WheelPoint(angle: .pi / 2, unitRadius: 0.34), WheelControl.play),
            (WheelPoint(angle: 0.4, unitRadius: 0.05), WheelControl.select),
        ]
        for (point, expected) in taps {
            var session = WheelSession()
            let down = session.send(.down(point), diameter: 320)
            XCTAssertNil(down.action)
            XCTAssertEqual(down.steps, 0)
            XCTAssertEqual(down.centerDown, expected == .select)
            let up = session.send(.up(point), diameter: 320)
            XCTAssertEqual(up.action, expected)
            XCTAssertFalse(up.centerDown)
            XCTAssertEqual(up.steps, 0)
        }

        var wobble = WheelSession()
        let next = WheelPoint(angle: 0, unitRadius: 0.34)
        _ = wobble.send(.down(next), diameter: 320)
        _ = wobble.send(.move(WheelPoint(angle: 0.05, unitRadius: 0.34)), diameter: 320)
        _ = wobble.send(.move(next), diameter: 320)
        XCTAssertEqual(wobble.send(.up(next), diameter: 320).action, .next)
    }

    func testCenterCapIsDownOnlyWhileTheFingerStaysOnIt() {
        var press = WheelSession()
        let center = WheelPoint(angle: 0.2, unitRadius: 0.05)
        XCTAssertTrue(press.send(.down(center), diameter: 320).centerDown)
        XCTAssertTrue(press.send(.move(WheelPoint(angle: 1.2, unitRadius: 0.1)), diameter: 320).centerDown)
        let released = press.send(.up(center), diameter: 320)
        XCTAssertFalse(released.centerDown)
        XCTAssertEqual(released.action, .select)

        var slide = WheelSession()
        XCTAssertTrue(slide.send(.down(center), diameter: 320).centerDown)
        let left = slide.send(.move(WheelPoint(angle: -.pi / 2, unitRadius: 0.30)), diameter: 320)
        XCTAssertFalse(left.centerDown)
        XCTAssertEqual(left.steps, 0)
        let spun = slide.send(.move(WheelPoint(angle: -.pi / 2 + WheelGesture.step * 2, unitRadius: 0.40)), diameter: 320)
        XCTAssertEqual(spun.steps, 2)
        var backward = WheelSession()
        _ = backward.send(.down(WheelPoint(angle: .pi / 2, unitRadius: 0.4)), diameter: 320)
        XCTAssertEqual(
            backward.send(.move(WheelPoint(angle: .pi / 2 - WheelGesture.step * 2, unitRadius: 0.4)), diameter: 320).steps,
            -2
        )
        XCTAssertFalse(spun.centerDown)
        let lift = slide.send(.up(WheelPoint(angle: -.pi / 2 + WheelGesture.step * 2, unitRadius: 0.40)), diameter: 320)
        XCTAssertNil(lift.action)
        XCTAssertFalse(lift.centerDown)

        var ring = WheelSession()
        XCTAssertFalse(ring.send(.down(WheelPoint(angle: 0, unitRadius: 0.4)), diameter: 320).centerDown)
    }

    func testKeyboardAndLabelsReachEveryCoreAction() {
        let commands = Dictionary(uniqueKeysWithValues: WheelKey.allCases.map { ($0, command(for: $0)) })
        XCTAssertEqual(commands[.up], .steps(-1))
        XCTAssertEqual(commands[.down], .steps(1))
        XCTAssertEqual(commands[.left], .control(.previous))
        XCTAssertEqual(commands[.right], .control(.next))
        XCTAssertEqual(commands[.escape], .control(.menu))
        XCTAssertEqual(commands[.enter], .control(.select))
        XCTAssertEqual(commands[.space], .control(.play))
        for control in WheelControl.allCases {
            XCTAssertTrue(commands.values.contains(.control(control)))
            XCTAssertFalse(accessibilityLabel(for: control).isEmpty)
        }
        XCTAssertEqual(accessibilityLabel(for: .select), "Select or switch seek mode")
        XCTAssertEqual(accessibilityLabel(for: .menu), "Menu or back")
        XCTAssertEqual(accessibilityLabel(for: .previous), "Previous track or item")
        XCTAssertEqual(accessibilityLabel(for: .next), "Next track or item")
        XCTAssertEqual(accessibilityLabel(for: .play), "Play or pause")
        XCTAssertEqual(accessibilityLabel(for: .up), "Move up")
        XCTAssertEqual(accessibilityLabel(for: .down), "Move down")
        XCTAssertEqual(Set(WheelControl.allCases.map { accessibilityLabel(for: $0) }).count, WheelControl.allCases.count)
    }

    func testBoundaryMoveIsSilentAndSelectionDiffersFromCenterImpact() {
        let track = sampleTrack(id: "a")
        let both = PlayerSettings(haptics: true, clicks: true)
        let rows = menuRows(page: .home(index: 0), tracks: [track], collection: .demo, settings: both)
        let top = NavigationState(surface: .player, page: .home(index: 0), collection: .demo, selectedTrackID: track.id, settings: both)
        let above = reduce(top, .wheel(-1), tracks: [track])
        XCTAssertEqual(above.state.page, .home(index: 0))
        XCTAssertEqual(outputs(above), [])

        let moved = reduce(top, .wheel(1), tracks: [track])
        XCTAssertEqual(moved.state.page, .home(index: 1))
        XCTAssertEqual(outputs(moved), [.selectionTick, .click])
        XCTAssertFalse(outputs(moved).contains(.centerImpact))

        let bottom = NavigationState(
            surface: .player,
            page: .home(index: rows.count - 1),
            collection: .demo,
            selectedTrackID: track.id,
            settings: both
        )
        let below = reduce(bottom, .wheel(1), tracks: [track])
        XCTAssertEqual(below.state.page.index, rows.count - 1)
        XCTAssertEqual(outputs(below), [])

        let shelf = NavigationState(surface: .player, page: .shelf(index: 0), collection: .demo, selectedTrackID: track.id, settings: both)
        let stuckShelf = reduce(shelf, .wheel(1), tracks: [track])
        XCTAssertEqual(stuckShelf.state.page, .shelf(index: 0))
        XCTAssertEqual(outputs(stuckShelf), [])

        let selected = reduce(moved.state, .select, tracks: [track])
        XCTAssertEqual(outputs(selected), [.centerImpact, .click])
        XCTAssertFalse(outputs(selected).contains(.selectionTick))
    }

    func testSoundAndHapticsStayIndependentWhileTransportContinues() {
        let track = sampleTrack(id: "a")
        let quiet = PlayerSettings(haptics: false, clicks: false)
        let playing = NavigationState(
            surface: .player,
            page: .nowPlaying(seekMode: false),
            collection: .demo,
            selectedTrackID: track.id,
            settings: quiet
        )
        let seek = reduce(playing, .wheel(3), tracks: [track])
        XCTAssertEqual(seek.state.page, .nowPlaying(seekMode: true))
        XCTAssertEqual(seek.effect.transport, .seek(by: 6))
        XCTAssertEqual(outputs(seek), [])
        let toggled = reduce(seek.state, .playPause, tracks: [track])
        XCTAssertEqual(toggled.effect.transport, .toggle)
        XCTAssertEqual(outputs(toggled), [])
        let skipped = reduce(playing, .next, tracks: [track])
        XCTAssertEqual(skipped.effect.transport, .skip(1))
        XCTAssertEqual(outputs(skipped), [])
        let restarted = reduce(playing, .previous, tracks: [track])
        XCTAssertEqual(restarted.effect.transport, .skip(-1))
        XCTAssertEqual(outputs(restarted), [])

        let soundOnly = NavigationState(
            surface: .player,
            page: .home(index: 0),
            collection: .demo,
            selectedTrackID: track.id,
            settings: PlayerSettings(haptics: false, clicks: true)
        )
        XCTAssertEqual(outputs(reduce(soundOnly, .wheel(1), tracks: [track])), [.click])
        XCTAssertEqual(outputs(reduce(soundOnly, .select, tracks: [track])), [.click])

        let hapticOnly = NavigationState(
            surface: .player,
            page: .home(index: 0),
            collection: .demo,
            selectedTrackID: track.id,
            settings: PlayerSettings(haptics: true, clicks: false)
        )
        XCTAssertEqual(outputs(reduce(hapticOnly, .wheel(1), tracks: [track])), [.selectionTick])
        XCTAssertEqual(outputs(reduce(hapticOnly, .select, tracks: [track])), [.centerImpact])
    }

    func testFiveTargetsStayReachableAtTheThreePhoneFrameCaps() {
        let phones = [(440.0, 956.0), (402.0, 874.0), (390.0, 844.0)]
        for (width, height) in phones {
            let diameters = [min(320, height * 0.42, width), min(width * 0.72, 320), 168.0]
            for diameter in diameters {
                let targets = wheelTargets(diameter: diameter)
                XCTAssertEqual(targets.map(\.control), WheelControl.allCases)
                XCTAssertGreaterThanOrEqual(diameter, 44)
                for target in targets {
                    XCTAssertGreaterThanOrEqual(target.width, 44, "\(diameter)")
                    XCTAssertGreaterThanOrEqual(target.height, 44, "\(diameter)")
                    XCTAssertGreaterThanOrEqual(target.x, 0)
                    XCTAssertGreaterThanOrEqual(target.y, 0)
                    XCTAssertLessThanOrEqual(target.x + target.width, diameter + 1e-6)
                    XCTAssertLessThanOrEqual(target.y + target.height, diameter + 1e-6)
                }
                XCTAssertEqual(control(at: WheelPoint(angle: -.pi / 2, unitRadius: 0.34), diameter: diameter), .menu)
                XCTAssertEqual(control(at: WheelPoint(angle: .pi, unitRadius: 0.34), diameter: diameter), .previous)
                XCTAssertEqual(control(at: WheelPoint(angle: 0, unitRadius: 0.34), diameter: diameter), .next)
                XCTAssertEqual(control(at: WheelPoint(angle: .pi / 2, unitRadius: 0.34), diameter: diameter), .play)
                XCTAssertEqual(control(at: WheelPoint(angle: 0, unitRadius: 0.02), diameter: diameter), .select)
            }
        }
    }

    func testTaggedMP3AndFLACAndDamagedBytes() {
        let mp3 = id3(title: "Glass Hours", artist: "Sora Vale", album: "Crosslight", disc: "2/3", track: "4/12")
        let tags = readTags(prefix: mp3)
        XCTAssertEqual(tags.title, "Glass Hours")
        XCTAssertEqual(tags.artist, "Sora Vale")
        XCTAssertEqual(tags.album, "Crosslight")
        XCTAssertEqual(tags.disc, 2)
        XCTAssertEqual(tags.trackNumber, 4)

        let flac = flacComment(title: "Low Orbit", artist: "Phase Index", album: "Soft Relay", pictureBytes: 32)
        let flacTags = readTags(prefix: flac)
        XCTAssertEqual(flacTags.title, "Low Orbit")
        XCTAssertEqual(flacTags.artist, "Phase Index")
        XCTAssertEqual(flacTags.album, "Soft Relay")

        XCTAssertEqual(readTags(prefix: Data([1, 2, 3, 4])), AudioTags())
        let real = try! Data(contentsOf: Fixture.audio.appendingPathComponent("glass.mp3"))
        XCTAssertNil(readTags(prefix: real).title)
        XCTAssertEqual(sniffFormat(header: real.prefix(16), filename: "glass.mp3"), .mp3)
        let orbit = try! Data(contentsOf: Fixture.audio.appendingPathComponent("orbit.flac"))
        XCTAssertEqual(sniffFormat(header: orbit.prefix(16), filename: "orbit.flac"), .flac)
    }

    func testRawAACIsNotTakenForMP3() {
        // An ADTS frame starts with the same eleven bits as an MP3 frame. Its layer bits are zero.
        let adts = Data([0xFF, 0xF1, 0x50, 0x80, 0x2B, 0x1F, 0xFC, 0xDC])
        XCTAssertEqual(sniffFormat(header: adts, filename: "song.aac"), .aac)
        XCTAssertEqual(sniffFormat(header: adts, filename: "song.mp3"), .aac)
        XCTAssertEqual(sniffFormat(header: Data([0xFF, 0xF9, 0x50, 0x80]), filename: "song"), .aac)
        // MPEG-1 and MPEG-2 layer III frames are still MP3.
        XCTAssertEqual(sniffFormat(header: Data([0xFF, 0xFB, 0x90, 0x64]), filename: "song.aac"), .mp3)
        XCTAssertEqual(sniffFormat(header: Data([0xFF, 0xF3, 0x90, 0x64]), filename: "song"), .mp3)
    }

    func testFilenameFallbackAndDiscOrder() {
        let described = describeTrack(relativePath: "Rips/glass.mp3", tags: AudioTags())
        XCTAssertEqual(described.title, "glass")
        XCTAssertEqual(described.artist, "Unknown artist")
        XCTAssertEqual(described.album, "Rips")
        XCTAssertEqual(described.folder, "Rips")
        XCTAssertEqual(described.disc, 1)

        let albums = groupAlbums([
            sampleTrack(id: "b", title: "Second", disc: 1, number: 2),
            sampleTrack(id: "a", title: "First", disc: 1, number: 1),
            sampleTrack(id: "c", title: "Disc two", disc: 2, number: 1),
        ])
        XCTAssertEqual(albums.count, 1)
        XCTAssertEqual(albums[0].tracks.map(\.id.rawValue), ["a", "b", "c"])
    }
    func testTiltSettlesToLevelHoweverThePhoneIsHeld() {
        // Held still at an angle from the first sample: that pose is level, and stays level.
        var held = TiltFilter()
        for _ in 0..<600 {
            let tilt = held.feed(gravityX: 0.35, gravityY: -0.62)
            XCTAssertEqual(tilt.x, 0, accuracy: 1e-9)
            XCTAssertEqual(tilt.y, 0, accuracy: 1e-9)
        }

        // Tip it and hold: the tilt answers within half a second, then lets go again.
        var tipped = TiltFilter()
        for _ in 0..<120 { tipped.feed(gravityX: 0, gravityY: -0.75) }
        var peak = 0.0
        for _ in 0..<30 { peak = max(peak, tipped.feed(gravityX: 0.30, gravityY: -0.75).x) }
        XCTAssertGreaterThan(peak, 0.45, "a 17 degree roll should be clearly felt")
        XCTAssertLessThanOrEqual(peak, 1)
        for _ in 0..<1200 { tipped.feed(gravityX: 0.30, gravityY: -0.75) }
        XCTAssertLessThan(abs(tipped.x), 0.02, "a held angle becomes the new level")
        XCTAssertLessThan(abs(tipped.y), 0.02)
    }

    func testTiltIgnoresTremorAndCannotOvershoot() {
        var shaky = TiltFilter()
        var worst = 0.0
        for sample in 0..<600 {
            let wobble = (sample % 2 == 0 ? 0.012 : -0.012)
            let tilt = shaky.feed(gravityX: wobble, gravityY: -0.75 - wobble)
            worst = max(worst, abs(tilt.x), abs(tilt.y))
        }
        // Under one percent of full deflection. The little there is comes from the first
        // sample being taken as the resting pose before the average is known.
        XCTAssertLessThan(worst, 0.01, "hand tremor must not move the player")

        // Thrown hard over: it reaches full deflection, never passes it, and then starts to settle.
        var thrown = TiltFilter()
        thrown.feed(gravityX: 0, gravityY: -1)
        var peak = 0.0
        for _ in 0..<200 {
            let tilt = thrown.feed(gravityX: 1, gravityY: 1)
            XCTAssertLessThanOrEqual(abs(tilt.x), 1)
            XCTAssertLessThanOrEqual(abs(tilt.y), 1)
            peak = max(peak, tilt.x)
        }
        XCTAssertGreaterThan(peak, 0.95)
        XCTAssertLessThan(thrown.x, peak, "by now it has begun to treat the new pose as level")
    }
}

private func outputs(_ step: NavStep) -> [SensoryOutput] {
    sensoryOutputs(haptic: step.effect.feedback.haptic, click: step.effect.feedback.click)
}

private func wrapAngle(_ angle: Double) -> Double {
    var value = angle
    while value > .pi { value -= 2 * .pi }
    while value <= -.pi { value += 2 * .pi }
    return value
}

private func id3(title: String, artist: String, album: String, disc: String, track: String) -> Data {
    func frame(_ id: String, _ text: String) -> Data {
        let body = Data([3]) + Data(text.utf8)
        var size = body.count
        var encoded = [UInt8](repeating: 0, count: 4)
        for index in stride(from: 3, through: 0, by: -1) {
            encoded[index] = UInt8(size & 0x7F)
            size >>= 7
        }
        return Data(id.utf8) + Data(encoded) + Data([0, 0]) + body
    }
    let frames = frame("TIT2", title) + frame("TPE1", artist) + frame("TALB", album) + frame("TPOS", disc) + frame("TRCK", track)
    var size = frames.count
    var encoded = [UInt8](repeating: 0, count: 4)
    for index in stride(from: 3, through: 0, by: -1) {
        encoded[index] = UInt8(size & 0x7F)
        size >>= 7
    }
    return Data("ID3".utf8) + Data([4, 0, 0]) + Data(encoded) + frames
}

private func flacComment(title: String, artist: String, album: String, pictureBytes: Int) -> Data {
    func row(_ key: String, _ value: String) -> Data {
        let text = Data("\(key)=\(value)".utf8)
        var length = UInt32(text.count).littleEndian
        return Data(bytes: &length, count: 4) + text
    }
    let vendor = Data("test".utf8)
    var vendorLength = UInt32(vendor.count).littleEndian
    var count = UInt32(3).littleEndian
    let block = Data(bytes: &vendorLength, count: 4) + vendor + Data(bytes: &count, count: 4)
        + row("TITLE", title) + row("ARTIST", artist) + row("ALBUM", album)
    var data = Data("fLaC".utf8)
    if pictureBytes > 0 {
        data.append(6)
        data.append(UInt8((pictureBytes >> 16) & 0xFF))
        data.append(UInt8((pictureBytes >> 8) & 0xFF))
        data.append(UInt8(pictureBytes & 0xFF))
        data.append(Data(repeating: 0, count: pictureBytes))
    }
    data.append(0x84)
    data.append(UInt8((block.count >> 16) & 0xFF))
    data.append(UInt8((block.count >> 8) & 0xFF))
    data.append(UInt8(block.count & 0xFF))
    data.append(block)
    return data

}
