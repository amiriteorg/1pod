import XCTest
@testable import OnePodCore

final class SongMenuTests: XCTestCase {
    private func id(_ raw: String) -> TrackID { TrackID(rawValue: raw)! }

    // MARK: Playlists the listener makes

    func testPlaylistsAreMadeFilledRenamedAndKept() throws {
        var lists = UserPlaylists()
        let first = lists.create(id: "p1")
        let second = lists.create(id: "p2")
        XCTAssertEqual([first.name, second.name], ["Playlist 1", "Playlist 2"])
        lists.add([id("a"), id("b"), id("a")], to: "p1")
        XCTAssertEqual(lists.list("p1")?.trackIDs.map(\.rawValue), ["a", "b", "a"], "a song can be in a playlist twice")
        lists.remove(at: 2, from: "p1")
        XCTAssertEqual(lists.list("p1")?.items, ["a", "b"])
        lists.rename("p2", to: "  Road trip ")
        lists.rename("p1", to: "   ")
        XCTAssertEqual(lists.sorted.map(\.name), ["Playlist 1", "Road trip"], "a blank name is not taken")
        lists.delete("p2")
        XCTAssertEqual(lists.lists.map(\.id), ["p1"])
        XCTAssertEqual(lists.create(id: "p3").name, "Playlist 2", "a freed name is used again")

        lists.addToOnTheGo([id("c"), id("d")])
        lists.remove(at: 0, from: nil)
        XCTAssertEqual(lists.onTheGo, ["d"])
        let saved = try XCTUnwrap(lists.saveOnTheGo(id: "otg"))
        XCTAssertEqual(saved.name, "On-The-Go 1")
        XCTAssertEqual(saved.items, ["d"])
        XCTAssertTrue(lists.onTheGo.isEmpty, "saving empties On-The-Go")
        XCTAssertNil(lists.saveOnTheGo(), "an empty On-The-Go is not saved")

        lists.addToOnTheGo([id("a")])
        lists.forget([id("a")])
        XCTAssertEqual(lists.list("p1")?.items, ["b"], "a deleted song leaves every playlist")
        XCTAssertTrue(lists.onTheGo.isEmpty)

        let data = try JSONEncoder().encode(lists)
        XCTAssertEqual(try JSONDecoder().decode(UserPlaylists.self, from: data), lists)
        XCTAssertEqual(try JSONDecoder().decode(UserPlaylists.self, from: Data("{}".utf8)), UserPlaylists())
    }

    // MARK: Deleting from the phone

    func testASongDeletedFromThePhoneIsGoneWithItsFileAndCover() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(root: root)
        _ = try store.import([
            ImportSource(relativePath: "Rips/glass.mp3", modifiedAtMillis: 1, fileURL: Fixture.audio.appendingPathComponent("glass.mp3")),
            ImportSource(relativePath: "Rips/orbit.flac", modifiedAtMillis: 2, fileURL: Fixture.audio.appendingPathComponent("orbit.flac")),
        ])
        let tracks = try store.ownedTracks()
        let glass = try XCTUnwrap(tracks.first { $0.format == .mp3 })
        let file = try store.fileURL(for: glass.id)
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))

        XCTAssertEqual(try store.delete([glass.id, id("not-there")]), [glass.id])
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path), "the file is gone")
        XCTAssertEqual(try store.ownedTracks().map(\.format), [.flac])
        XCTAssertNil(try store.hasArtwork(glass.id), "and so is anything kept about its cover")
        store.close()

        // A file nothing refers to, as a delete that stopped halfway leaves, is cleared on opening.
        let orphan = root.appendingPathComponent("owned/left-behind.mp3")
        try Data("x".utf8).write(to: orphan)
        let reopened = try LibraryStore(root: root)
        XCTAssertFalse(FileManager.default.fileExists(atPath: orphan.path))
        let kept = try XCTUnwrap(reopened.ownedTracks().first)
        XCTAssertTrue(FileManager.default.fileExists(atPath: try reopened.fileURL(for: kept.id).path), "a song still in the library keeps its file")
        reopened.close()
    }

    // MARK: Holding the center

    func testHoldingTheCenterOpensWhatCanBeDoneWithASongOrAnAlbum() {
        let tracks = [sampleTrack(id: "a", title: "A", album: "One"), sampleTrack(id: "b", title: "B", album: "Two")]
        let album = groupAlbums(tracks)[0]
        var state = NavigationState(surface: .player, page: .album(album.key, index: 0), collection: .owned, selectedTrackID: tracks[0].id)

        var held = reduce(state, .hold, tracks: tracks)
        XCTAssertEqual(held.state.page, .songMenu(id("a"), index: 0))
        XCTAssertEqual(held.state.backStack.last, .album(album.key, index: 0), "MENU goes back to the album")
        XCTAssertNil(held.effect.transport, "holding plays nothing")

        state.page = .albums(index: 1)
        held = reduce(state, .hold, tracks: tracks)
        XCTAssertEqual(held.state.page, .albumMenu(groupAlbums(tracks)[1].key, index: 0))

        state.page = .shelf(index: 0)
        XCTAssertEqual(reduce(state, .hold, tracks: tracks).state.page, .albumMenu(album.key, index: 0))

        state.page = .nowPlaying(seekMode: false)
        XCTAssertEqual(reduce(state, .hold, tracks: tracks).state.page, .songMenu(id("a"), index: 0))

        state.page = .settings(index: 0)
        XCTAssertEqual(reduce(state, .hold, tracks: tracks).state.page, .settings(index: 0), "held on a setting, nothing happens")

        var demo = state
        demo.collection = .demo
        demo.page = .songs(index: 0)
        XCTAssertEqual(reduce(demo, .hold, tracks: tracks).state.page, .songs(index: 0), "the demo songs are not the listener's to change")

        XCTAssertTrue(menuRows(page: .songMenu(id("a"), index: 0), tracks: tracks, collection: .owned, settings: PlayerSettings()).isEmpty, "the app supplies its rows")
    }
}
