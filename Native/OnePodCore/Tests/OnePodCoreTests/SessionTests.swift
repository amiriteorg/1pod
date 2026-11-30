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
