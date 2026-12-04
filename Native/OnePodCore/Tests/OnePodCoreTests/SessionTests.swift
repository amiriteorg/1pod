import XCTest
@testable import OnePodCore

final class SessionTests: XCTestCase {
    func testRemoteCommandsPauseSeekAndResumeTheSameFile() throws {
        let engine = ManualEngine()
        let controller = PlaybackController(engine: engine)
        let file = Fixture.audio.appendingPathComponent("glass.mp3")
        var track = sampleTrack(id: "g", title: "Glass Hours")
        track.format = .mp3
        try controller.play(track, url: file, collection: .owned)
        var session = PlaybackSession(playing: true)
        XCTAssertEqual(session.handle(.remotePause), .pause)
        controller.pause()
        XCTAssertFalse(engine.isPlaying)
        XCTAssertEqual(controller.checkpoint?.wasPlaying, false)
        XCTAssertEqual(session.handle(.remotePlay), .play)
        try controller.play(track, url: file, collection: .owned)
        XCTAssertTrue(engine.isPlaying)
        XCTAssertEqual(engine.loadedURL, file)
        XCTAssertEqual(session.handle(.remoteSeek(6)), .seek(6))
        controller.seek(to: 6)
        XCTAssertEqual(engine.position, 6)
        XCTAssertEqual(session.handle(.remoteToggle), .toggle)
        XCTAssertFalse(session.playing)
        XCTAssertEqual(session.handle(.remoteNext), .next)
        XCTAssertEqual(session.handle(.remotePrevious), .previous)
        XCTAssertThrowsError(try controller.play(track, url: URL(string: "https://example.com/a.mp3")!, collection: .owned)) { error in
            XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
        }
        XCTAssertEqual(engine.loadedURL, file)
        XCTAssertEqual(controller.track?.id, track.id)
        XCTAssertEqual(track.format, .mp3)

        // A song from the listener's music server streams over HTTPS, and over nothing else.
        let song = ServerSong(id: "s-1", title: "Shout", artist: "Tears for Fears", album: "Songs From The Big Chair", albumArtist: "", track: 1, disc: 1, seconds: 393, suffix: "flac", byteLength: 1, cover: nil)
        let streamed = try XCTUnwrap(serverTrack(song))
        XCTAssertTrue(streamed.id.isFromServer)
        XCTAssertFalse(track.id.isFromServer)
        for refused in ["http://music.example.org/rest/stream.view?id=s-1", "ftp://music.example.org/a.flac"] {
            XCTAssertThrowsError(try controller.play(streamed, url: URL(string: refused)!, collection: .owned)) { error in
                XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
            }
        }
        XCTAssertEqual(engine.loadedURL, file)
        let stream = URL(string: "https://music.example.org/rest/stream.view?id=s-1")!
        try controller.play(streamed, url: stream, collection: .owned)
        XCTAssertEqual(engine.loadedURL, stream)
        XCTAssertEqual(controller.track?.id, streamed.id)
        // A library track whose id only looks like one is still refused the network.
        var lookalike = track
        lookalike.id = try XCTUnwrap(TrackID(rawValue: "cloud-1"))
        XCTAssertThrowsError(try controller.play(lookalike, url: stream, collection: .owned))
    }

    func testRouteChangeKeepsTheCodecAndUnplugPauses() {
        var track = sampleTrack(id: "o", title: "Low Orbit")
        track.format = .flac
        var session = PlaybackSession(route: .speaker, playing: true)
        let bluetooth = routeCommand(reason: .other, previousPort: "Speaker", currentPort: "BluetoothA2DPOutput")
        XCTAssertEqual(bluetooth, .routeChanged(.bluetooth))
        XCTAssertEqual(session.handle(bluetooth), .none)
        XCTAssertTrue(session.playing)
        XCTAssertEqual(session.route, .bluetooth)
        XCTAssertEqual(track.format, .flac)
        let wired = routeCommand(reason: .other, previousPort: "BluetoothA2DPOutput", currentPort: "Headphones")
        XCTAssertEqual(wired, .routeChanged(.wired))
        XCTAssertEqual(session.handle(wired), .none)
        XCTAssertTrue(session.playing)
        XCTAssertEqual(session.route, .wired)
        let unplug = routeCommand(reason: .oldDeviceUnavailable, previousPort: "Headphones", currentPort: "Speaker")
        XCTAssertEqual(unplug, .routeDeviceRemoved(.wired))
        XCTAssertEqual(session.handle(unplug), .pause)
        XCTAssertFalse(session.playing)
        XCTAssertEqual(session.route, .speaker)
        XCTAssertEqual(track.format, .flac)
        let dropped = routeCommand(reason: .oldDeviceUnavailable, previousPort: "BluetoothHFP", currentPort: nil)
        XCTAssertEqual(dropped, .routeDeviceRemoved(.bluetooth))
        XCTAssertEqual(outputRoute(portType: "USBAudio"), .wired)
        XCTAssertEqual(outputRoute(portType: "AirPlay"), .other)
    }

    func testInterruptionResumesOnlyWhenAudioWasPlaying() {
        var playing = PlaybackSession(playing: true)
        XCTAssertEqual(playing.handle(.interruptionBegan), .pause)
        XCTAssertTrue(playing.resumeAfterInterruption)
        XCTAssertFalse(playing.playing)
        XCTAssertEqual(playing.handle(.interruptionEnded(shouldResume: true)), .play)
        XCTAssertTrue(playing.playing)
        XCTAssertFalse(playing.resumeAfterInterruption)

        var quiet = PlaybackSession(playing: false)
        XCTAssertEqual(quiet.handle(.interruptionBegan), .pause)
        XCTAssertFalse(quiet.resumeAfterInterruption)
        XCTAssertEqual(quiet.handle(.interruptionEnded(shouldResume: true)), .none)
        XCTAssertFalse(quiet.playing)

        var blocked = PlaybackSession(playing: true)
        _ = blocked.handle(.interruptionBegan)
        XCTAssertEqual(blocked.handle(.interruptionEnded(shouldResume: false)), .none)
        XCTAssertFalse(blocked.playing)
    }

    func testSubsequentTrackReplacesTheLoadedFileOnce() throws {
        let engine = LoadLog()
        let controller = PlaybackController(engine: engine)
        let first = Fixture.audio.appendingPathComponent("glass.mp3")
        let second = Fixture.audio.appendingPathComponent("orbit.flac")
        let glass = sampleTrack(id: "g", title: "glass")
        var orbit = sampleTrack(id: "o", title: "orbit")
        orbit.format = .flac
        try controller.play(glass, url: first, collection: .owned)
        let before = engine.loads.count
        try controller.advanceAfterEnd(tracks: [glass, orbit], url: { $0.id == glass.id ? first : second })
        XCTAssertEqual(engine.loads.count - before, 1)
        XCTAssertEqual(engine.loads, [first, second])
        XCTAssertEqual(engine.loadedURL, second)
        XCTAssertEqual(controller.track?.format, .flac)
        XCTAssertTrue(engine.isPlaying)
    }

    func testTheLockScreenIsToldWhenWhatItShowsIsNoLongerTrue() {
        func info(_ title: String = "Shout", duration: Double = 300, elapsed: Double, rate: Double = 1) -> NowPlayingInfo {
            NowPlayingInfo(title: title, artist: "Tears for Fears", album: "Songs From The Big Chair", duration: duration, elapsed: elapsed, rate: rate)
        }
        var gate = NowPlayingGate()
        XCTAssertTrue(gate.isStale(info(elapsed: 0), now: 100))
        XCTAssertTrue(gate.pass(info(elapsed: 0), extra: "a", now: 100))
        // It moves by itself: ten seconds on, at ten seconds, there is nothing to tell.
        XCTAssertEqual(gate.shown(at: 110), 10)
        XCTAssertFalse(gate.pass(info(elapsed: 10), extra: "a", now: 110))
        XCTAssertFalse(gate.pass(info(elapsed: 10.8), extra: "a", now: 110))
        // Another song, as at the end of one or from a button on the lock screen.
        XCTAssertTrue(gate.pass(info("The Working Hour", duration: 0, elapsed: 0), extra: "b", now: 111))
        // Its length, once it is known.
        XCTAssertTrue(gate.pass(info("The Working Hour", duration: 390, elapsed: 0.2), extra: "b", now: 111.2))
        // It stood still while it loaded, so the playhead is ahead of the sound.
        XCTAssertFalse(gate.isStale(info("The Working Hour", duration: 390, elapsed: 0.2), now: 112))
        XCTAssertTrue(gate.pass(info("The Working Hour", duration: 390, elapsed: 0.3), extra: "b", now: 114))
        // A seek, a pause, a cover that came later, and a place in another list.
        XCTAssertTrue(gate.pass(info("The Working Hour", duration: 390, elapsed: 200), extra: "b", now: 115))
        XCTAssertTrue(gate.pass(info("The Working Hour", duration: 390, elapsed: 201, rate: 0), extra: "b", now: 116))
        XCTAssertFalse(gate.pass(info("The Working Hour", duration: 390, elapsed: 201, rate: 0), extra: "b", now: 900), "paused, it stays")
        XCTAssertTrue(gate.pass(info("The Working Hour", duration: 390, elapsed: 201, rate: 0), extra: "c", now: 901))
        // Asked to say it again, it does.
        gate.reset()
        XCTAssertTrue(gate.pass(info("The Working Hour", duration: 390, elapsed: 201, rate: 0), extra: "c", now: 902))
    }

    func testTheLockScreenIsToldTheSpeedABookPlaysAt() {
        let book = sampleTrack(id: "book", title: "Chapter One")
        var gate = NowPlayingGate()
        let start = nowPlayingInfo(track: book, position: 0, duration: 3600, playing: true, speed: 1.5)
        XCTAssertEqual(start.rate, 1.5)
        XCTAssertEqual(start.defaultRate, 1.5)
        XCTAssertTrue(gate.pass(start, extra: "a", now: 100))
        // At 1.5×, the playhead the system moves by itself keeps up with the sound: nothing to tell.
        for second in 1...60 {
            let now = 100 + Double(second)
            let info = nowPlayingInfo(track: book, position: Double(second) * 1.5, duration: 3600, playing: true, speed: 1.5)
            XCTAssertFalse(gate.pass(info, extra: "a", now: now), "told again at \(second) s")
        }
        // Paused, it stands still, and still says the speed it plays at.
        let paused = nowPlayingInfo(track: book, position: 90, duration: 3600, playing: false, speed: 1.5)
        XCTAssertEqual(paused.rate, 0)
        XCTAssertEqual(paused.defaultRate, 1.5)
        XCTAssertTrue(gate.pass(paused, extra: "a", now: 161))
        // Another speed while paused is told too.
        XCTAssertTrue(gate.pass(nowPlayingInfo(track: book, position: 90, duration: 3600, playing: false, speed: 2), extra: "a", now: 162))
    }
}

private final class LoadLog: PlaybackEngine {
    private let inner = ManualEngine()
    private(set) var loads: [URL] = []

    func load(_ url: URL) throws {
        loads.append(url)
        try inner.load(url)
    }

    func play() { inner.play() }
    func pause() { inner.pause() }
    var isPlaying: Bool { inner.isPlaying }
    var position: TimeInterval { inner.position }
    func seek(to time: TimeInterval) { inner.seek(to: time) }
    var duration: TimeInterval { inner.duration }
    var loadedURL: URL? { inner.loadedURL }
}
