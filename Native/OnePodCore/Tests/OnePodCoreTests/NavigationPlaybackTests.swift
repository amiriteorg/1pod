import XCTest
@testable import OnePodCore

final class NavigationPlaybackTests: XCTestCase {
    func testLibraryImportAlbumNowPlaying() throws {
        let demo = DemoCatalog.tracks(audioDirectory: Fixture.audio)
        var state = NavigationState.launch(demo: demo, owned: [], savedCollection: nil, checkpoint: nil, settings: PlayerSettings())
        XCTAssertEqual(state.page, .nowPlaying(seekMode: false))
        XCTAssertEqual(state.selectedTrackID?.rawValue, "orbit")
        state = reduce(state, .showLibrary, tracks: demo).state
        XCTAssertEqual(state.surface, .library)
        state = reduce(state, .openImport, tracks: demo).state
        XCTAssertEqual(state.page, .importMusic(index: 0))
        let present = reduce(state, .select, tracks: demo)
        XCTAssertEqual(present.effect.present, .files)
        XCTAssertEqual(present.effect.feedback.haptic, .centerPress)

        let owned = sampleTrack(id: "owned-1", title: "glass", album: "Rips", folder: "Rips")
        state = reduce(present.state, .importFinished(added: 1), tracks: [owned]).state
        XCTAssertEqual(state.collection, .owned)
        XCTAssertEqual(state.page, .songs(index: 0))
        state = reduce(state, .showLibrary, tracks: [owned]).state
        state = reduce(state, .openAlbum(AlbumKey(artist: "Artist", title: "Rips")), tracks: [owned]).state
        guard case .album(let key, let index) = state.page else {
            return XCTFail("expected the album")
        }
        XCTAssertEqual(key.title, "Rips")
        XCTAssertEqual(index, 0)
        let playing = reduce(state, .select, tracks: [owned])
        XCTAssertEqual(playing.state.page, .nowPlaying(seekMode: false))
        XCTAssertEqual(playing.effect.transport, .play(owned.id))
        XCTAssertEqual(playing.state.surface, .player)
    }

    func testWheelBoundaryDoesNotTickAndDisabledHapticsStayQuiet() {
        let track = sampleTrack(id: "a")
        var state = NavigationState(
            surface: .player,
            page: .home(index: 0),
            collection: .demo,
            selectedTrackID: track.id,
            settings: PlayerSettings(haptics: false, clicks: false)
        )
        let stuck = reduce(state, .wheel(-1), tracks: [track])
        XCTAssertEqual(stuck.state.page, .home(index: 0))
        XCTAssertNil(stuck.effect.feedback.haptic)
        XCTAssertFalse(stuck.effect.feedback.click)
        state.settings.haptics = true
        let moved = reduce(state, .wheel(1), tracks: [track])
        XCTAssertEqual(moved.state.page, .home(index: 1))
        XCTAssertEqual(moved.effect.feedback.haptic, .selection)
        let seek = reduce(
            NavigationState(surface: .player, page: .nowPlaying(seekMode: false), collection: .demo, selectedTrackID: track.id),
            .wheel(2),
            tracks: [track]
        )
        XCTAssertEqual(seek.state.page, .nowPlaying(seekMode: true))
        XCTAssertEqual(seek.effect.transport, .seek(by: 4))
    }

    func testLibraryToggleKeepsTheLibrarySurface() {
        let demo = [sampleTrack(id: "demo", title: "Low Orbit")]
        let state = NavigationState(surface: .library, page: .home(index: 0), collection: .demo, selectedTrackID: demo[0].id)
        let step = reduce(state, .toggleCollection, tracks: demo)
        XCTAssertEqual(step.state.collection, .owned)
        XCTAssertEqual(step.state.surface, .library)
        XCTAssertNil(step.state.selectedTrackID)
    }

    func testMenuOrderReachesImport() {
        let track = sampleTrack(id: "a")
        var state = NavigationState(surface: .player, page: .home(index: 5), collection: .demo, selectedTrackID: track.id)
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .importMusic(index: 0))
        let folder = reduce(state, .wheel(1), tracks: [track])
        XCTAssertEqual(folder.state.page, .importMusic(index: 1))
        XCTAssertEqual(reduce(folder.state, .select, tracks: [track]).effect.present, .folder)
    }

    func testPlaybackOfOwnedFilesPauseSeekSkipAndRestore() throws {
        let engine = ManualEngine()
        let controller = PlaybackController(engine: engine)
        let mp3 = Fixture.audio.appendingPathComponent("glass.mp3")
        let flac = Fixture.audio.appendingPathComponent("orbit.flac")
        let glass = sampleTrack(id: "g", title: "glass")
        var orbit = sampleTrack(id: "o", title: "orbit", album: "Soft Relay")
        orbit.format = .flac
        try controller.play(glass, url: mp3, collection: .owned)
        XCTAssertEqual(engine.loadedURL, mp3)
        XCTAssertTrue(engine.isPlaying)
        XCTAssertEqual(try Data(contentsOf: engine.loadedURL!), try Data(contentsOf: mp3))
        controller.pause()
        XCTAssertFalse(engine.isPlaying)
        XCTAssertEqual(controller.checkpoint?.wasPlaying, false)
        try controller.toggle()
        XCTAssertTrue(engine.isPlaying)
        controller.seek(by: 4)
        XCTAssertEqual(engine.position, 4)
        try controller.skip(delta: -1, tracks: [glass, orbit], url: { $0.id == glass.id ? mp3 : flac })
        XCTAssertEqual(engine.position, 0)
        XCTAssertEqual(engine.loadedURL, mp3)
        engine.position = 1
        try controller.skip(delta: 1, tracks: [glass, orbit], url: { $0.id == glass.id ? mp3 : flac })
        XCTAssertEqual(engine.loadedURL, flac)
        XCTAssertEqual(try Data(contentsOf: flac), try Data(contentsOf: engine.loadedURL!))
        XCTAssertTrue(engine.isPlaying)
        try controller.advanceAfterEnd(tracks: [glass, orbit], url: { $0.id == glass.id ? mp3 : flac })
        XCTAssertFalse(engine.isPlaying)
        let saved = try XCTUnwrap(controller.checkpoint)
        let restoredEngine = ManualEngine()
        let restored = PlaybackController(engine: restoredEngine)
        try restored.restore(
            PlaybackCheckpoint(collection: .owned, trackID: orbit.id, position: 9, wasPlaying: true),
            track: orbit,
            url: flac
        )
        XCTAssertFalse(restoredEngine.isPlaying)
        XCTAssertEqual(restoredEngine.position, 9)
        XCTAssertEqual(restored.checkpoint?.wasPlaying, true)
        XCTAssertEqual(restored.track?.id, orbit.id)
        let info = nowPlayingInfo(track: orbit, position: 9, duration: 20.43, playing: false)
        XCTAssertEqual(info.title, "orbit")
        XCTAssertEqual(info.rate, 0)
        XCTAssertEqual(saved.trackID, orbit.id)
    }

    func testLibrarySongPlaysAndSettingsCyclesTheShellControls() {
        let first = sampleTrack(id: "owned-1", title: "Glass Hours")
        let second = sampleTrack(id: "owned-2", title: "Cold Inlet")
        let library = NavigationState(
            surface: .library,
            page: .home(index: 0),
            collection: .owned,
            selectedTrackID: nil
        )
        let played = reduce(library, .play(first.id), tracks: [first, second])
        XCTAssertEqual(played.state.surface, .player)
        XCTAssertEqual(played.state.page, .nowPlaying(seekMode: false))
        XCTAssertEqual(played.state.selectedTrackID, first.id)
        XCTAssertEqual(played.effect.transport, .play(first.id))
        XCTAssertEqual(played.state.backStack, [.home(index: 0)])

        let again = reduce(played.state, .play(second.id), tracks: [first, second])
        XCTAssertEqual(again.state.page, .nowPlaying(seekMode: false))
        XCTAssertEqual(again.state.backStack, played.state.backStack)
        XCTAssertEqual(again.state.selectedTrackID, second.id)
        XCTAssertEqual(again.effect.transport, .play(second.id))

        let opened = reduce(again.state, .openSettings, tracks: [first, second])
        XCTAssertEqual(opened.state.surface, .player)
        XCTAssertEqual(opened.state.page, .settings(index: 0))
        let rows = menuRows(
            page: opened.state.page,
            tracks: [first, second],
            collection: .owned,
            settings: opened.state.settings
        )
        XCTAssertEqual(rows.map(\.title), ["Shell", "LCD accent", "Wheel tint", "Click sound", "Haptics"])

        var wheelRow = opened.state
        wheelRow.page = .settings(index: 2)
        let carbon = reduce(wheelRow, .select, tracks: [first, second])
        XCTAssertEqual(carbon.state.settings.wheel, .carbon)
        XCTAssertEqual(carbon.state.page, .settings(index: 2))

        var lcdRow = carbon.state
        lcdRow.page = .settings(index: 1)
        let violet = reduce(lcdRow, .select, tracks: [first, second])
        XCTAssertEqual(violet.state.settings.lcd, .violet)
        XCTAssertEqual(violet.state.settings.wheel, .carbon)

        let seek = reduce(
            NavigationState(
                surface: .player,
                page: .nowPlaying(seekMode: false),
                collection: .owned,
                selectedTrackID: second.id,
                settings: violet.state.settings
            ),
            .wheel(1),
            tracks: [first, second]
        )
        XCTAssertEqual(seek.effect.transport, .seek(by: 2))
    }
}
